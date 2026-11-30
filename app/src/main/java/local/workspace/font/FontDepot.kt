package local.workspace.font

import android.graphics.Paint
import android.graphics.Typeface
import local.workspace.R
import local.workspace.tr
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.net.ssl.HttpsURLConnection

internal data class WorkspaceFont(val id: String, val label: String, val file: File, val monospace: Boolean)

internal enum class NerdFont(val label: String, val asset: String, val regular: String) {
    FiraCode("Fira Code", "FiraCode.zip", "FiraCodeNerdFontMono-Regular.ttf"),
    JetBrains("JetBrains Mono", "JetBrainsMono.zip", "JetBrainsMonoNerdFontMono-Regular.ttf"),
    Commit("Commit Mono", "CommitMono.zip", "CommitMonoNerdFontMono-Regular.otf"),
    Hack("Hack", "Hack.zip", "HackNerdFontMono-Regular.ttf"),
    Geist("Geist Mono", "GeistMono.zip", "GeistMonoNerdFontMono-Regular.otf"),
}

internal class FontDepot(files: File) {
    private val root = File(files, "fonts").apply { mkdirs() }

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

    fun download(family: NerdFont, progress: (Int) -> Unit): WorkspaceFont {
        val release = open("https://api.github.com/repos/ryanoasis/nerd-fonts/releases/latest") { input ->
            val bytes = input.readNBytes(1048577)
            require(bytes.size <= 1048576)
            JSONObject(bytes.toString(Charsets.UTF_8))
        }
        val tag = release.getString("tag_name")
        require(tag.matches(Regex("v[0-9.]+")))
        val assets = release.getJSONArray("assets")
        val item = (0 until assets.length()).asSequence().map(assets::getJSONObject)
            .firstOrNull { it.optString("name") == family.asset } ?: error(tr(R.string.font_package_unavailable))
        val expected = item.getString("digest").removePrefix("sha256:")
        val size = item.getLong("size")
        val url = item.getString("browser_download_url")
        require(digestPattern.matches(expected) && size in 1..(160L * 1024 * 1024) &&
            url == "https://github.com/ryanoasis/nerd-fonts/releases/download/$tag/${family.asset}") {
            tr(R.string.font_package_unavailable)
        }
        readFont(File(root, expected))?.let { return it }
        val stage = Files.createTempDirectory(root.toPath(), ".nerd-").toFile()
        try {
            val zipPath = File(stage, "download.zip")
            val digest = MessageDigest.getInstance("SHA-256")
            val received = open(url) { input ->
                zipPath.outputStream().use { output ->
                    DigestInputStream(input, digest).copyToBounded(output, size) { progress((it * 100 / size).toInt()) }
                }
            }
            require(received == size && digest.hex() == expected) { tr(R.string.text_driver_sha_256_or_size_verification_failed) }
            ZipFile(zipPath).use { zip ->
                val base = family.regular.substringBeforeLast('.')
                val font = zip.entries().asSequence().firstOrNull {
                    val name = it.name.substringAfterLast('/')
                    !it.isDirectory && name.substringBeforeLast('.') == base &&
                        name.substringAfterLast('.') in listOf("ttf", "otf")
                } ?: error(tr(R.string.font_package_unavailable))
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
        require(magic in listOf(listOf<Byte>(0, 1, 0, 0), "OTTO".encodeToByteArray().toList())) { tr(R.string.font_invalid_file) }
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

    private fun <T> open(url: String, read: (InputStream) -> T): T {
        var uri = URI(url)
        repeat(6) {
            require(uri.scheme == "https" && uri.userInfo == null && uri.port == -1 && uri.host in hosts)
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12000
                connection.readTimeout = 20000
                connection.setRequestProperty("User-Agent", "Wayland-Workspace")
                when (val status = connection.responseCode) {
                    200 -> return connection.inputStream.use(read)
                    301, 302, 303, 307, 308 -> uri = uri.resolve(checkNotNull(connection.getHeaderField("Location")))
                    else -> error(tr(R.string.text_lfdev_returned_http_1, status))
                }
            } finally {
                connection.disconnect()
            }
        }
        error(tr(R.string.text_too_many_lfdev_download_redirects))
    }

    private companion object {
        val digestPattern = Regex("[0-9a-f]{64}")
        const val maxFont = 24L * 1024 * 1024
        val hosts = setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
    }
}
