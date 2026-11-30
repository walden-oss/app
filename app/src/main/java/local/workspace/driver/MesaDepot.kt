package local.workspace.driver

import local.workspace.R
import local.workspace.tr

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile
import local.workspace.model.GuestRelease
import javax.net.ssl.HttpsURLConnection

internal enum class MesaGpu(val label: String, val library: String, val manifest: String) {
    PanVk("Mali · PanVK", "libvulkan_panfrost.so", "panfrost_icd.aarch64.json"),
    Turnip("Adreno · Turnip", "libvulkan_freedreno.so", "freedreno_icd.aarch64.json"),
}

private enum class ReleaseSeries(val prefix: String, val asset: String, val gpu: MesaGpu) {
    PanVk("panvk", "panvk", MesaGpu.PanVk),
    Turnip("turnip", "turnip", MesaGpu.Turnip),
    Mesa("mesa", "mesa-for-android-container", MesaGpu.Turnip),
}

internal enum class MesaSource(val label: String, val repo: String, val family: MesaGpu?) {
    LFDev("LFDev", "lfdevs/mesa-for-android-container", null),
    ZenithBlue("ZenithBlue", "zenithblue-oss/panvk-kbase-android", MesaGpu.PanVk),
    Nihui("nihui", "nihui/mesa-turnip-android-driver", MesaGpu.Turnip),
    Banners("Banners", "The412Banner/Banners-Turnip", MesaGpu.Turnip),
}

internal enum class DriverFormat { DistributionTar, Library, Zip }

internal data class DriverAsset(val name: String, val digest: String, val bytes: Long, val url: String)

internal data class MesaRelease(
    val tag: String, val file: DriverAsset, val target: String, val gpu: MesaGpu, val source: MesaSource,
    val format: DriverFormat, val manifest: DriverAsset? = null,
) {
    val digest get() = file.digest
    val bytes get() = file.bytes
}

internal data class MesaInstall(
    val id: String, val label: String, val target: String, val gpu: MesaGpu, val directory: File,
    val originalName: String = "",
) {
    val androidDownload get() = target == androidTarget
    val downloadFile get() = when {
        !androidDownload -> null
        originalName.endsWith(".zip") -> File(directory, "android-driver.zip").takeIf(File::isFile)
        else -> File(directory, gpu.library).takeIf(File::isFile)
    }

    fun supports(guest: GuestRelease?): Boolean = when (target) {
        androidTarget -> false
        glibcTarget -> guest?.id != "alpine"
        else -> guest?.target == null || guest.target == target
    }

    companion object {
        const val guestDirectory = "/tmp/workspace-driver"
        const val androidTarget = "android_bionic"
        const val glibcTarget = "linux_glibc"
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
                    val assets = release.getJSONArray("assets")
                    val files = (0 until assets.length()).mapNotNull { index -> asset(assets.getJSONObject(index), source, tag) }
                    for (file in files) {
                        val row = when (source) {
                            MesaSource.LFDev -> distroRelease(tag, file)
                            MesaSource.ZenithBlue -> when (file.name) {
                                "libvulkan_panfrost-glibc-aarch64.so" -> files.firstOrNull { it.name == MesaGpu.PanVk.manifest }
                                    ?.let { MesaRelease(tag, file, MesaInstall.glibcTarget, MesaGpu.PanVk, source, DriverFormat.Library, it) }
                                "libvulkan_panfrost-android-aarch64.so" -> MesaRelease(tag, file, MesaInstall.androidTarget,
                                    MesaGpu.PanVk, source, DriverFormat.Library)
                                else -> null
                            }
                            MesaSource.Nihui -> if (file.name == "mesa-turnip-android-$tag.zip") MesaRelease(tag, file,
                                MesaInstall.androidTarget, MesaGpu.Turnip, source, DriverFormat.Zip) else null
                            MesaSource.Banners -> if (file.name.startsWith("Turnip-$tag") && file.name.endsWith(".zip"))
                                MesaRelease(tag, file, if (file.name.endsWith("-Linux.zip")) MesaInstall.glibcTarget
                                    else MesaInstall.androidTarget, MesaGpu.Turnip, source, DriverFormat.Zip) else null
                        }
                        if (row != null) add(row)
                    }
                }
            }
            MesaCatalogPage(releases, records.length() == PAGE_SIZE)
        }

    private fun distroRelease(tag: String, file: DriverAsset): MesaRelease? {
        val series = ReleaseSeries.entries.firstOrNull { tag.startsWith("${it.prefix}-") } ?: return null
        val prefix = "${series.asset}_${tag.removePrefix("${series.prefix}-")}_"
        val suffix = "_arm64.tar.gz"
        if (!file.name.startsWith(prefix) || !file.name.endsWith(suffix)) return null
        val target = file.name.removePrefix(prefix).removeSuffix(suffix)
        if (!validTarget(target)) return null
        return MesaRelease(tag, file, target, series.gpu, MesaSource.LFDev, DriverFormat.DistributionTar)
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
            val target = receipt.getString("target")
            val gpu = MesaGpu.valueOf(receipt.getString("gpu"))
            require(validTarget(target) && File(directory, gpu.library).isFile &&
                (target == MesaInstall.androidTarget || File(directory, "driver.json").isFile))
            MesaInstall(id, receipt.getString("label"), target, gpu, directory, receipt.optString("originalName"))
        }.getOrNull()
    }

    @Synchronized
    fun download(release: MesaRelease, progress: (Long) -> Unit): MesaInstall {
        find(release.digest)?.let { return it }
        val manifest = release.manifest?.let(::downloadManifest)
        val label = if (release.source == MesaSource.LFDev) release.tag else "${release.source.label} · ${release.tag}"
        return open(release.file.url) { input ->
            install(input, label, release.target, release.gpu, release.digest, release.bytes, release.format, manifest, release.file.name, progress)
        }
    }

    @Synchronized
    fun import(input: InputStream, target: String, gpu: MesaGpu): MesaInstall =
        install(input, tr(R.string.text_local_archive), target, gpu, null, null, DriverFormat.DistributionTar, null, "") {}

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
        format: DriverFormat, manifest: JSONObject?, originalName: String, progress: (Long) -> Unit,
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
            find(id)?.let {
                require(it.target == target && it.gpu == gpu) { tr(R.string.text_this_archive_is_already_cached_for_a_different_distribution_or_gp) }
                return it
            }
            val payload = File(stage, "payload").apply { mkdir() }
            Os.chmod(payload.path, 493)
            val library = File(payload, gpu.library)
            val icd = when (format) {
                DriverFormat.DistributionTar -> unpackTar(archive, payload, gpu)
                DriverFormat.Library -> { Files.move(archive.toPath(), library.toPath()); manifest }
                DriverFormat.Zip -> unpackZip(archive, library, gpu)
            }
            validateDriver(library, gpu, icd, target)
            if (target == MesaInstall.androidTarget && format == DriverFormat.Zip)
                Files.move(archive.toPath(), File(payload, "android-driver.zip").toPath())
            File(payload, "package.json").writeText(JSONObject().put("label", label).put("target", target)
                .put("gpu", gpu.name).put("sha256", id).put("originalName", originalName).toString())
            Files.move(payload.toPath(), File(root, id).toPath(), ATOMIC_MOVE)
            return checkNotNull(find(id))
        } finally {
            stage.deleteRecursively()
        }
    }

    private fun unpackTar(archive: File, output: File, gpu: MesaGpu): JSONObject? {
        var icd: JSONObject? = null
        val library = File(output, gpu.library)
        TarArchiveInputStream(GZIPInputStream(archive.inputStream().buffered())).use { tar ->
            var entries = 0
            var expanded = 0L
            while (true) {
                val entry = tar.nextEntry ?: break
                val path = entry.name.removePrefix("./")
                expanded += entry.size
                require(++entries <= 4096 && expanded in 0..(512L * 1024 * 1024)) { tr(R.string.text_unexpected_unpacked_driver_size) }
                require(!path.startsWith('/') && path.split('/').none { it == ".." }) { tr(R.string.text_invalid_driver_archive_path) }
                if (!entry.isFile || entry.isSymbolicLink || entry.isLink) continue
                when {
                    path.matches(Regex("usr/(lib|lib64)(/[a-z0-9_-]+)?/${Regex.escape(gpu.library)}")) -> {
                        require(!library.exists() && entry.size in 4096..(192L * 1024 * 1024))
                        library.outputStream().use { tar.copyTo(it) }
                    }
                    path == "usr/share/vulkan/icd.d/${gpu.manifest}" -> {
                        require(icd == null && entry.size in 1..16384)
                        icd = JSONObject(tar.readBytes().toString(Charsets.UTF_8))
                    }
                }
            }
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

    private fun validateDriver(library: File, gpu: MesaGpu, icd: JSONObject?, target: String) {
        require(library.isFile) { tr(R.string.text_archive_is_missing_1, gpu.library) }
        val elf = library.inputStream().use { it.readNBytes(20) }
        require(elf.size == 20 && elf[0] == 0x7f.toByte() && elf.copyOfRange(1, 7)
            .contentEquals(byteArrayOf(69, 76, 70, 2, 1, 1)) && elf[16] == 3.toByte() &&
            elf[17] == 0.toByte() && elf[18] == 183.toByte() && elf[19] == 0.toByte()) { tr(R.string.text_driver_must_be_an_arm64_elf_shared_library) }
        library.setReadable(true, false)
        if (target == MesaInstall.androidTarget) return
        val manifest = checkNotNull(icd) { tr(R.string.text_archive_is_missing_1, gpu.manifest) }
        val driver = manifest.getJSONObject("ICD")
        require(driver.getString("library_path").substringAfterLast('/') == gpu.library) { tr(R.string.text_icd_points_to_a_different_library) }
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
        private const val PAGE_SIZE = 12
        private val safeName = Regex("[A-Za-z0-9._-]{1,180}")
        private const val COMPRESSED_LIMIT = 128L * 1024 * 1024
        private val allowedHosts = setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
        fun validId(value: String) = value.matches(Regex("[0-9a-f]{64}"))
        fun validTarget(value: String) = value.matches(Regex("[a-z][a-z0-9.]{0,23}(_[a-z0-9.]{1,24})?"))
    }
}
