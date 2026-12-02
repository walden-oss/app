package com.w57736e.walden.font

import android.graphics.Paint
import android.graphics.Typeface
import com.w57736e.walden.R
import com.w57736e.walden.appearance.AppearanceHttp
import com.w57736e.walden.tr
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

internal data class WorkspaceFont(val id: String, val label: String, val file: File, val monospace: Boolean)

internal data class NerdFont(
    val family: String, val label: String, val version: String, val license: String,
    val download: String, val digest: String, val size: Long,
)

internal class FontDepot(files: File) {
    private val root = File(files, "fonts").apply { mkdirs() }

    @Volatile private var cached: List<NerdFont>? = null

    fun installed(): List<WorkspaceFont> = root.listFiles().orEmpty().mapNotNull(::readFont).sortedBy { it.label }

    private fun readFont(folder: File): WorkspaceFont? {
        if (!digestPattern.matches(folder.name)) return null
        return runCatching {
            val info = JSONObject(File(folder, "font.json").readText())
            val font = File(folder, "regular.sfnt")
            require(font.isFile)
            WorkspaceFont(folder.name, info.getString("label"), font, info.getBoolean("monospace"))
        }.getOrNull()
    }

    fun import(input: InputStream, label: String, monospace: Boolean): WorkspaceFont {
        val stage = Files.createTempDirectory(root.toPath(), ".font-").toFile()
        try {
            val font = File(stage, "regular.sfnt")
            val digest = MessageDigest.getInstance("SHA-256")
            font.outputStream().use { output -> DigestInputStream(input, digest).copyToBounded(output, maxFont) }
            return install(stage, digest.hex(), label, monospace)
        } finally {
            stage.deleteRecursively()
        }
    }

    fun catalog(refresh: Boolean): List<NerdFont> {
        cached?.takeUnless { refresh }?.let { return it }
        // The repository's root fonts.json links to this tracked metadata file.
        val metadata = AppearanceHttp.json(
            "https://raw.githubusercontent.com/ryanoasis/nerd-fonts/master/bin/scripts/lib/fonts.json").getJSONArray("fonts")
        val release = AppearanceHttp.json("https://api.github.com/repos/ryanoasis/nerd-fonts/releases/latest")
        val tag = release.getString("tag_name")
        require(tag.matches(Regex("v[0-9.]+")))
        val assets = release.getJSONArray("assets")
        val byName = (0 until assets.length()).map(assets::getJSONObject).associateBy { it.getString("name") }
        return (0 until metadata.length()).mapNotNull { index ->
            val font = metadata.getJSONObject(index)
            val family = font.optString("folderName")
            if (!family.matches(Regex("[A-Za-z0-9_-]{1,60}")) || family == "NerdFontsSymbolsOnly") return@mapNotNull null
            val asset = "$family.zip"
            val binary = byName[asset] ?: return@mapNotNull null
            val expected = binary.optString("digest").removePrefix("sha256:")
            val size = binary.optLong("size")
            val url = binary.optString("browser_download_url")
            if (!digestPattern.matches(expected) || size !in 1..(160L * 1024 * 1024) ||
                url != "https://github.com/ryanoasis/nerd-fonts/releases/download/$tag/$asset") return@mapNotNull null
            NerdFont(family, font.optString("unpatchedName").ifBlank { family }, font.optString("version"),
                font.optString("licenseId"), url, expected, size)
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label }).also {
            require(it.isNotEmpty()) { tr(R.string.font_package_unavailable) }
            cached = it
        }
    }

    fun download(family: NerdFont, progress: (Int) -> Unit): WorkspaceFont {
        val expected = family.digest
        val size = family.size
        readFont(File(root, expected))?.let { return it }
        val stage = Files.createTempDirectory(root.toPath(), ".nerd-").toFile()
        try {
            val zipPath = File(stage, "download.zip")
            val digest = MessageDigest.getInstance("SHA-256")
            val received = AppearanceHttp.read(family.download) { input ->
                zipPath.outputStream().use { output ->
                    DigestInputStream(input, digest).copyToBounded(output, size) { progress((it * 100 / size).toInt()) }
                }
            }
            require(received == size && digest.hex() == expected) { tr(R.string.text_driver_sha_256_or_size_verification_failed) }
            ZipFile(zipPath).use { zip ->
                val font = zip.entries().asSequence().filter {
                    !it.isDirectory && regularMono.matches(it.name.substringAfterLast('/'))
                }.minWithOrNull(compareBy({ !it.name.substringAfterLast('/').startsWith(family.family, ignoreCase = true) },
                    { it.name.length }, { it.name })) ?: error(tr(R.string.font_package_unavailable))
                require(font.size in 1..maxFont)
                zip.getInputStream(font).use { input ->
                    File(stage, "regular.sfnt").outputStream().use { output -> input.copyToBounded(output, maxFont) }
                }
            }
            check(zipPath.delete())
            return install(stage, expected, "${family.label} Nerd Font Mono", true)
        } finally {
            stage.deleteRecursively()
        }
    }

    @Synchronized
    private fun install(stage: File, id: String, label: String, requireMono: Boolean): WorkspaceFont {
        val existing = readFont(File(root, id))
        if (existing != null) {
            require(!requireMono || existing.monospace) { tr(R.string.font_monospace_required) }
            return existing
        }
        val font = File(stage, "regular.sfnt")
        val magic = font.inputStream().use { it.readNBytes(4).toList() }
        require(magic in listOf(listOf<Byte>(0, 1, 0, 0), "OTTO".encodeToByteArray().toList(), "ttcf".encodeToByteArray().toList())) { tr(R.string.font_invalid_file) }
        val loaded = android.graphics.fonts.Font.Builder(font).build()
        val face = Typeface.CustomFallbackBuilder(android.graphics.fonts.FontFamily.Builder(loaded).build())
            .setSystemFallback("sans-serif").build()
        val paint = Paint().apply { typeface = face; textSize = 32f }
        val width = paint.measureText("M")
        val monospace = width > 0 && listOf("W", "i", "0", "_", " ").all { kotlin.math.abs(paint.measureText(it) - width) < .05f }
        require(!requireMono || monospace) { tr(R.string.font_monospace_required) }
        File(stage, "font.json").writeText(JSONObject().put("label", label).put("monospace", monospace).toString())
        val destination = File(root, id)
        Files.move(stage.toPath(), destination.toPath(), ATOMIC_MOVE)
        return checkNotNull(readFont(destination))
    }

    private fun InputStream.copyToBounded(output: java.io.OutputStream, limit: Long, progress: (Long) -> Unit = {}): Long {
        var total = 0L
        val buffer = ByteArray(65536)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val count = read(buffer)
            if (count == -1) return total
            total += count
            require(total <= limit) { tr(R.string.font_invalid_file) }
            output.write(buffer, 0, count)
            progress(total)
        }
    }

    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

    private companion object {
        val digestPattern = Regex("[0-9a-f]{64}")
        val regularMono = Regex(".+NerdFontMono-Regular\\.(ttf|otf)", RegexOption.IGNORE_CASE)
        const val maxFont = 24L * 1024 * 1024
    }
}
