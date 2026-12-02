package com.w57736e.walden.driver

import com.w57736e.walden.R
import com.w57736e.walden.tr

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.model.GuestArchitecture
import javax.net.ssl.HttpsURLConnection

internal data class MesaInstall(
    val id: String, val label: String, val target: String, val gpu: MesaGpu, val directory: File,
    val originalName: String = "", val source: MesaSource? = null, val match: DriverMatch = DriverMatch(),
    val architecture: GuestArchitecture = GuestArchitecture.ARM64, val layout: Int = 1,
    private val recordedPresentation: DriverPresentation? = null,
) {
    val androidDownload get() = target == androidTarget || target == bannerlatorTarget
    val distributionSpecific get() = !androidDownload && target != glibcTarget
    val presentation by lazy {
        recordedPresentation ?: if (gpu == MesaGpu.PanVk && !androidDownload) {
            runCatching { DriverPresentation.detect(File(directory, gpu.library)) }.getOrDefault(DriverPresentation())
        } else DriverPresentation()
    }
    val downloadFile get() = when {
        !androidDownload -> null
        originalName.endsWith(".zip") -> File(directory, "android-driver.zip").takeIf(File::isFile)
        else -> File(directory, gpu.library).takeIf(File::isFile)
    }

    fun accepts(device: DriverDevice) = device.accepts(gpu, architecture) && match.accepts(device)

    fun supports(guest: Distribution?) = supportsLinuxDriver(target, architecture, guest)

    companion object {
        const val guestDirectory = "/tmp/workspace-driver"
        const val guestPayload = "/tmp/workspace-driver-payload"
        const val androidTarget = "android_bionic"
        const val bannerlatorTarget = "android_wayland"
        const val glibcTarget = "linux_glibc"
    }
}

internal data class DriverPresentation(val ahb: Boolean = false, val nestedHeap: Boolean = false) {
    fun encode() = JSONObject().put("ahb", ahb).put("nestedHeap", nestedHeap)

    companion object {
        fun decode(record: JSONObject) = DriverPresentation(record.optBoolean("ahb"), record.optBoolean("nestedHeap"))

        fun detect(library: File): DriverPresentation {
            val variables = listOf("\u0000PIPERELLA_AHB_SOCKET\u0000", "\u0000PROBE_WSI_AHB\u0000", "\u0000PROBE_WSI_NESTED_HEAP\u0000")
            val remaining = variables.toMutableSet()
            library.inputStream().buffered().use { input ->
                val bytes = ByteArray(65536)
                var tail = ""
                while (remaining.isNotEmpty()) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    val block = tail + String(bytes, 0, count, Charsets.ISO_8859_1)
                    remaining.removeAll { it in block }
                    tail = block.takeLast(32)
                }
            }
            return DriverPresentation(variables[0] !in remaining && variables[1] !in remaining, variables[2] !in remaining)
        }
    }
}

internal fun supportsLinuxDriver(target: String, architecture: GuestArchitecture, guest: Distribution?): Boolean {
    if (target == MesaInstall.androidTarget || target == MesaInstall.bannerlatorTarget) return false
    val portable = target == MesaInstall.glibcTarget
    if (guest == null) return portable
    if ((guest.architecture ?: GuestArchitecture.host) != architecture) return false
    return if (portable) guest.release?.id != "alpine" else guest.release?.target == target
}

internal fun makeDriverReadable(directory: File) {
    Files.walk(directory.toPath()).use { files ->
        files.forEach { file ->
            when {
                Files.isDirectory(file, NOFOLLOW_LINKS) -> Os.chmod(file.toString(), 493)
                Files.isRegularFile(file, NOFOLLOW_LINKS) -> Os.chmod(file.toString(), 420)
            }
        }
    }
}

internal data class MesaCatalogPage(val releases: List<MesaRelease>, val more: Boolean)

internal class MesaDepot(files: File) {
    private val root = File(files, "mesa").apply { mkdirs() }

    fun releases(source: MesaSource, page: Int): MesaCatalogPage =
        open("https://api.github.com/repos/${source.repo}/releases?per_page=$PAGE_SIZE&page=$page") { input ->
            val data = input.readNBytes(4 * 1024 * 1024 + 1)
            require(data.size <= 4 * 1024 * 1024) { tr(R.string.text_lfdev_release_catalog_is_too_large) }
            val records = JSONArray(data.toString(Charsets.UTF_8))
            val releases = buildList {
                for (i in 0 until records.length()) {
                    val release = records.getJSONObject(i)
                    if (release.optBoolean("draft")) continue
                    val tag = release.getString("tag_name")
                    if (!safeName.matches(tag)) continue
                    val notes = release.optString("body")
                    val assets = release.getJSONArray("assets")
                    val files = (0 until assets.length()).mapNotNull { index -> asset(assets.getJSONObject(index), source, tag) }
                    addAll(source.parse(UpstreamDriverRelease(tag, notes, files)))
                }
            }
            MesaCatalogPage(releases, records.length() == PAGE_SIZE)
        }

    private fun asset(item: JSONObject, source: MesaSource, tag: String): DriverAsset? {
        val name = item.getString("name")
        val rawDigest = item.optString("digest")
        val digest = rawDigest.removePrefix("sha256:")
        val bytes = item.optLong("size")
        val url = item.getString("browser_download_url")
        return if (safeName.matches(name) && rawDigest == "sha256:$digest" && validId(digest) &&
            bytes in 1..COMPRESSED_LIMIT &&
            url == "https://github.com/${source.repo}/releases/download/$tag/$name") DriverAsset(name, digest, bytes, url)
        else null
    }

    fun installed(): List<MesaInstall> = root.listFiles().orEmpty().mapNotNull { find(it.name) }
        .sortedByDescending { it.directory.lastModified() }

    fun find(id: String): MesaInstall? {
        if (!validId(id)) return null
        val directory = File(root, id)
        return runCatching {
            val receipt = JSONObject(File(directory, "package.json").readText())
            val original = receipt.optString("originalName")
            val storedLabel = receipt.getString("label")
            val legacy = legacySource(original, storedLabel)
            val source = MesaSource.identify(receipt.optString("source")) ?: legacy?.source
            // Older receipts used this separator for both the source and the variant.
            val label = if (source == null) storedLabel.replace(legacyLabelSeparator, " ")
                else storedLabel.removePrefix(source.label + legacyLabelSeparator).substringBefore(legacyLabelSeparator)
            val target = legacy?.target ?: receipt.getString("target")
            val gpu = MesaGpu.valueOf(receipt.getString("gpu"))
            val install = MesaInstall(id, label, target, gpu, directory, original, source,
                receipt.optJSONObject("match")?.let(DriverMatch::decode) ?: legacy?.match ?: DriverMatch(),
                receipt.optString("architecture").takeIf(String::isNotEmpty)?.let(GuestArchitecture::valueOf) ?: GuestArchitecture.ARM64,
                receipt.optInt("layout", 1), receipt.optJSONObject("presentation")?.let(DriverPresentation::decode))
            require(validTarget(target) && File(directory, gpu.library).isFile &&
                (install.androidDownload || File(directory, "driver.json").isFile))
            install
        }.getOrNull()
    }

    private val legacyLabelSeparator = " \u00b7 "

    private fun legacySource(name: String, label: String): MesaRelease? {
        val tag = when {
            name.startsWith("Turnip-v") -> Regex("Turnip-(v[0-9.]+-[0-9]{8}(?:-r[0-9]+)?)").find(name)?.groupValues?.get(1)
            name.startsWith("mesa-turnip-android-") -> name.removePrefix("mesa-turnip-android-").removeSuffix(".zip")
            name.startsWith("libvulkan_panfrost-") -> label.substringAfter(legacyLabelSeparator).substringBefore(legacyLabelSeparator)
            else -> label
        } ?: return null
        val file = DriverAsset(name, "", 0, "")
        return MesaSource.entries.firstNotNullOfOrNull {
            it.parse(UpstreamDriverRelease(tag, "", listOf(file))).firstOrNull()
        }
    }

    @Synchronized
    fun remove(id: String) {
        require(validId(id))
        val directory = File(root, id)
        if (!directory.exists()) return
        val trash = Files.createTempDirectory(root.toPath(), ".removed-").toFile()
        try {
            Files.move(directory.toPath(), File(trash, "package").toPath(), ATOMIC_MOVE)
        } finally {
            trash.deleteRecursively()
        }
    }

    @Synchronized
    fun download(release: MesaRelease, progress: (Long) -> Unit): MesaInstall {
        find(release.digest)?.takeUnless { it.needsPayloadUpdate(release) }?.let { return it }
        val manifest = release.manifest?.let(::downloadManifest)
        return open(release.file.url) { input ->
            install(input, release.tag, release.target, release.gpu, release.digest, release.bytes, release.format, manifest,
                release.file.name, release.source, release.architecture, release.match, progress)
        }
    }

    @Synchronized
    fun import(input: InputStream, target: String, gpu: MesaGpu, architecture: GuestArchitecture): MesaInstall =
        install(input, tr(R.string.text_local_archive), target, gpu, null, null, DriverFormat.DistributionTar, null,
            "", null, architecture, DriverMatch()) {}

    private fun downloadManifest(asset: DriverAsset): JSONObject = open(asset.url) { input ->
        require(asset.bytes in 1..16384)
        val data = input.readNBytes(asset.bytes.toInt() + 1)
        require(data.size.toLong() == asset.bytes && sha256(data) == asset.digest) {
            tr(R.string.text_driver_sha_256_or_size_verification_failed)
        }
        JSONObject(data.toString(Charsets.UTF_8))
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun install(
        input: InputStream, label: String, target: String, gpu: MesaGpu, expected: String?, length: Long?,
        format: DriverFormat, manifest: JSONObject?, originalName: String, source: MesaSource?,
        architecture: GuestArchitecture, match: DriverMatch, progress: (Long) -> Unit,
    ): MesaInstall {
        require(validTarget(target)) { tr(R.string.text_invalid_distribution_abi) }
        val stage = Files.createTempDirectory(root.toPath(), ".mesa-").toFile()
        try {
            val archive = File(stage, "archive.tar.gz")
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            archive.outputStream().use { output ->
                val bytes = ByteArray(65536)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val count = input.read(bytes)
                    if (count < 0) break
                    size += count
                    require(size <= (length ?: COMPRESSED_LIMIT)) { tr(R.string.text_driver_archive_exceeds_the_expected_size) }
                    digest.update(bytes, 0, count)
                    output.write(bytes, 0, count)
                    progress(size)
                }
            }
            val id = digest.digest().joinToString("") { "%02x".format(it) }
            require((length == null || size == length) && (expected == null || id == expected)) { tr(R.string.text_driver_sha_256_or_size_verification_failed) }
            val previous = find(id)
            if (previous != null) {
                require(previous.target == target && previous.gpu == gpu && previous.architecture == architecture) {
                    tr(R.string.text_this_archive_is_already_cached_for_a_different_distribution_or_gp)
                }
                if (previous.layout >= 2 || !originalName.startsWith("mesa-for-android-container_")) return previous
            }
            val payload = File(stage, "payload").apply { mkdir() }
            Os.chmod(payload.path, 493)
            val library = File(payload, gpu.library)
            val icd = when (format) {
                DriverFormat.DistributionTar -> unpackTar(archive, payload, gpu)
                DriverFormat.Library -> { Files.move(archive.toPath(), library.toPath()); manifest }
                DriverFormat.Zip -> unpackZip(archive, library, gpu)
            }
            validateDriver(library, gpu, icd, target, architecture)
            val presentation = if (gpu == MesaGpu.PanVk && target !in setOf(MesaInstall.androidTarget, MesaInstall.bannerlatorTarget))
                DriverPresentation.detect(library) else DriverPresentation()
            if (target in setOf(MesaInstall.androidTarget, MesaInstall.bannerlatorTarget) && format == DriverFormat.Zip)
                Files.move(archive.toPath(), File(payload, "android-driver.zip").toPath())
            File(payload, "package.json").writeText(JSONObject().put("label", label).put("target", target)
                .put("gpu", gpu.name).put("sha256", id).put("originalName", originalName)
                .put("source", source?.id).put("match", match.encode()).put("architecture", architecture.name)
                .put("presentation", presentation.encode()).put("layout", 2).toString())
            if (target !in setOf(MesaInstall.androidTarget, MesaInstall.bannerlatorTarget)) makeDriverReadable(payload)
            val destination = File(root, id).toPath()
            val backup = File(stage, "previous").toPath()
            if (previous != null) Files.move(destination, backup, ATOMIC_MOVE)
            try {
                Files.move(payload.toPath(), destination, ATOMIC_MOVE)
            } catch (error: Exception) {
                if (previous != null) Files.move(backup, destination, ATOMIC_MOVE)
                throw error
            }
            return checkNotNull(find(id))
        } finally {
            stage.deleteRecursively()
        }
    }

    private fun unpackTar(archive: File, output: File, gpu: MesaGpu): JSONObject? {
        var icd: JSONObject? = null
        val copied = mutableMapOf<String, File>()
        val links = mutableMapOf<String, String>()
        val library = File(output, gpu.library)
        var entries = 0
        var expanded = 0L
        fun unpack(input: InputStream, nested: Boolean) {
            val stream = input.buffered().apply { mark(2) }
            val header = stream.read() to stream.read()
            stream.reset()
            val contents = when (header) {
                31 to 139 -> GZIPInputStream(stream)
                253 to 55 -> XZInputStream(stream, 128 * 1024)
                else -> stream
            }
            TarArchiveInputStream(contents).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    val path = entry.name.removePrefix("./")
                    expanded += entry.size
                    require(++entries <= 8192 && expanded in 0..(512L * 1024 * 1024)) { tr(R.string.text_unexpected_unpacked_driver_size) }
                    require(!path.startsWith('/') && path.split('/').none { it == ".." }) { tr(R.string.text_invalid_driver_archive_path) }
                    if (nested && archPackage.matches(path) && entry.isFile && !entry.isSymbolicLink && !entry.isLink) {
                        val member = object : FilterInputStream(tar) { override fun close() = Unit }
                        unpack(member, nested = false)
                        continue
                    }
                    if (gpu.isManifestPath(path) && entry.isFile &&
                        !entry.isSymbolicLink && !entry.isLink) {
                        require(icd == null && entry.size in 1..16384)
                        icd = JSONObject(tar.readBytes().toString(Charsets.UTF_8))
                        continue
                    }
                    val relative = archiveLibrary.matchEntire(path)?.groupValues?.get(1) ?: continue
                    val destination = when {
                        relative == gpu.library -> library
                        mesaLibrary.matches(relative) -> File(output, "lib/$relative")
                        else -> continue
                    }
                    if (entry.isSymbolicLink || entry.isLink) {
                        val link = Path.of(entry.linkName)
                        if (link.isAbsolute) continue
                        val parent = if (entry.isSymbolicLink) Path.of(path).parent else Path.of("")
                        links[path] = parent.resolve(link).normalize().toString()
                    } else {
                        if (!entry.isFile) continue
                        require(entry.size in 1..(192L * 1024 * 1024) && !destination.exists())
                        destination.parentFile?.mkdirs()
                        destination.outputStream().use { tar.copyTo(it) }
                    }
                    require(copied.put(path, destination) == null)
                }
            }
        }
        archive.inputStream().use { unpack(it, nested = true) }
        // Only materialize aliases to files we selected from the same archive.
        for ((path, target) in links) {
            val source = copied.getValue(path).toPath()
            val destination = copied[target]?.toPath() ?: continue
            Files.createDirectories(source.parent)
            Files.createSymbolicLink(source, source.parent.relativize(destination))
        }
        for ((path, _) in links) {
            val alias = copied.getValue(path)
            if (!alias.isFile) Files.deleteIfExists(alias.toPath())
        }
        return icd
    }

    private fun unpackZip(archive: File, library: File, gpu: MesaGpu): JSONObject? = ZipFile(archive).use { zip ->
        require(zip.size() <= 4096) { tr(R.string.text_unexpected_unpacked_driver_size) }
        fun matching(name: String) = zip.entries().asSequence().filter { !it.isDirectory && it.name.removePrefix("./") == name }
            .toList().singleOrNull()
        val entry = requireNotNull(matching(gpu.library)) { tr(R.string.text_archive_is_missing_1, gpu.library) }
        require(entry.size in 4096..(192L * 1024 * 1024))
        zip.getInputStream(entry).use { input ->
            library.outputStream().use { output ->
                val buffer = ByteArray(65536)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= entry.size)
                    output.write(buffer, 0, count)
                }
                require(total == entry.size)
            }
        }
        matching(gpu.manifest)?.let {
            require(it.size in 1..16384)
            val data = zip.getInputStream(it).use { stream -> stream.readNBytes(it.size.toInt() + 1) }
            require(data.size.toLong() == it.size)
            JSONObject(data.toString(Charsets.UTF_8))
        }
    }

    private fun validateDriver(library: File, gpu: MesaGpu, icd: JSONObject?, target: String, architecture: GuestArchitecture) {
        require(library.isFile) { tr(R.string.text_archive_is_missing_1, gpu.library) }
        val elf = library.inputStream().use { it.readNBytes(64) }
        require(GuestArchitecture.identify(elf) == architecture && elf[16] == 3.toByte() && elf[17] == 0.toByte()) {
            tr(R.string.driver_invalid_elf, architecture.nameOnLinux)
        }
        library.setReadable(true, false)
        if (target in setOf(MesaInstall.androidTarget, MesaInstall.bannerlatorTarget)) return
        val manifest = checkNotNull(icd) { tr(R.string.text_archive_is_missing_1, gpu.manifest) }
        val driver = manifest.getJSONObject("ICD")
        require(driver.getString("library_path").substringAfterLast('/') in
            setOf(gpu.library, gpu.library.removeSuffix(".so") + "-glibc-aarch64.so")) { tr(R.string.text_icd_points_to_a_different_library) }
        driver.put("library_path", "${MesaInstall.guestDirectory}/${gpu.library}")
        File(library.parentFile, "driver.json").apply {
            writeText(manifest.toString())
            setReadable(true, false)
        }
    }

    private fun <T> open(url: String, consume: (InputStream) -> T): T {
        var uri = URI(url)
        repeat(6) {
            require(uri.scheme == "https" && uri.userInfo == null && uri.port == -1 && uri.host in allowedHosts) {
                tr(R.string.text_unsupported_lfdev_download_address)
            }
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12000
                connection.readTimeout = 20000
                connection.setRequestProperty("User-Agent", "Wayland-Workspace")
                val status = connection.responseCode
                if (status in listOf(301, 302, 303, 307, 308)) {
                    uri = uri.resolve(checkNotNull(connection.getHeaderField("Location")))
                } else {
                    require(status == 200) { tr(R.string.text_lfdev_returned_http_1, status) }
                    return connection.inputStream.use(consume)
                }
            } finally {
                connection.disconnect()
            }
        }
        error(tr(R.string.text_too_many_lfdev_download_redirects))
    }

    companion object {
        private val archPackage = Regex("""(?:mesa|vulkan-freedreno)-[A-Za-z0-9:._-]+\.pkg\.tar\.xz""")
        private val archiveLibrary = Regex("usr/lib(?:64)?/(?:[a-z0-9]+-linux-[a-z0-9-]+/)?(.+)")
        private val mesaLibrary = Regex("""(?:lib(?:EGL_mesa|GLX_mesa|gbm|xml2|glapi|tva_drm_shim_wayland|gallium-[A-Za-z0-9._-]+)\.so(?:\.[0-9]+)*|dri/[A-Za-z0-9_-]+_(?:dri|drv_video)\.so|gbm/dri_gbm\.so)""")
        private const val PAGE_SIZE = 12
        private val safeName = Regex("[A-Za-z0-9._-]{1,180}")
        private const val COMPRESSED_LIMIT = 128L * 1024 * 1024
        private val allowedHosts = setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
        fun validId(value: String) = value.matches(Regex("[0-9a-f]{64}"))
        fun validTarget(value: String) = value.matches(Regex("[a-z][a-z0-9.]{0,23}(_[a-z0-9.]{1,24})?"))
    }
}

internal fun MesaInstall.needsPayloadUpdate(release: MesaRelease) =
    layout < 2 && release.file.name.startsWith("mesa-for-android-container_")
