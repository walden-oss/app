package local.workspace.driver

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

internal data class MesaRelease(
    val tag: String, val asset: String, val target: String, val gpu: MesaGpu,
    val digest: String, val bytes: Long, val url: String,
)

internal data class MesaInstall(
    val id: String, val label: String, val target: String, val gpu: MesaGpu, val directory: File,
) {
    companion object { const val guestDirectory = "/tmp/workspace-driver" }
}

internal data class MesaCatalogPage(val releases: List<MesaRelease>, val more: Boolean)

internal class MesaDepot(files: File) {
    private val root = File(files, "mesa").apply { mkdirs() }

    fun releases(page: Int): MesaCatalogPage = open("$URL_API&page=$page") { input ->
        val data = input.readNBytes(2 * 1024 * 1024 + 1)
        require(data.size <= 2 * 1024 * 1024) { "LFDev 发布索引过大" }
        val releases = JSONArray(data.toString(Charsets.UTF_8))
        val supported = buildList {
            for (i in 0 until releases.length()) {
                val release = releases.getJSONObject(i)
                if (release.optBoolean("draft")) continue
                val tag = release.getString("tag_name")
                val series = ReleaseSeries.entries.firstOrNull { tag.startsWith("${it.prefix}-") } ?: continue
                val prefix = "${series.asset}_${tag.removePrefix("${series.prefix}-")}_"
                val assets = release.getJSONArray("assets")
                for (j in 0 until assets.length()) {
                    val item = assets.getJSONObject(j)
                    val asset = item.getString("name")
                    if (!asset.startsWith(prefix) || !asset.endsWith("_arm64.tar.gz")) continue
                    val target = asset.removePrefix(prefix).removeSuffix("_arm64.tar.gz")
                    val rawDigest = item.optString("digest")
                    val digest = rawDigest.removePrefix("sha256:")
                    val bytes = item.optLong("size")
                    val url = item.getString("browser_download_url")
                    if (rawDigest == "sha256:$digest" && validId(digest) && validTarget(target) &&
                        bytes in 1..COMPRESSED_LIMIT &&
                        url == "https://github.com/lfdevs/mesa-for-android-container/releases/download/$tag/$asset") {
                        add(MesaRelease(tag, asset, target, series.gpu, digest, bytes, url))
                    }
                }
            }
        }
        MesaCatalogPage(supported, releases.length() == 30)
    }

    fun installed(): List<MesaInstall> = root.listFiles().orEmpty().mapNotNull { find(it.name) }
        .sortedByDescending { it.directory.lastModified() }

    fun find(id: String): MesaInstall? {
        if (!validId(id)) return null
        val directory = File(root, id)
        return runCatching {
            val receipt = JSONObject(File(directory, "package.json").readText())
            val target = receipt.getString("target")
            require(validTarget(target) && File(directory, "driver.json").isFile)
            MesaInstall(id, receipt.getString("label"), target, MesaGpu.valueOf(receipt.getString("gpu")), directory)
        }.getOrNull()
    }

    @Synchronized
    fun download(release: MesaRelease, progress: (Long) -> Unit): MesaInstall {
        find(release.digest)?.let { return it }
        return open(release.url) { input ->
            install(input, release.tag, release.target, release.gpu, release.digest, release.bytes, progress)
        }
    }

    @Synchronized
    fun import(input: InputStream, target: String, gpu: MesaGpu): MesaInstall =
        install(input, "本地归档", target, gpu, null, null) {}

    private fun install(
        input: InputStream, label: String, target: String, gpu: MesaGpu, expected: String?, length: Long?,
        progress: (Long) -> Unit,
    ): MesaInstall {
        require(validTarget(target)) { "无效的发行版 ABI" }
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
                    require(size <= (length ?: COMPRESSED_LIMIT)) { "驱动归档超过预期大小" }
                    digest.update(bytes, 0, count)
                    output.write(bytes, 0, count)
                    progress(size)
                }
            }
            val id = digest.digest().joinToString("") { "%02x".format(it) }
            require((length == null || size == length) && (expected == null || id == expected)) { "驱动 SHA‑256 或大小校验失败" }
            find(id)?.let {
                require(it.target == target && it.gpu == gpu) { "此归档已保存为另一发行版或 GPU" }
                return it
            }
            val payload = File(stage, "payload").apply { mkdir() }
            Os.chmod(payload.path, 493)
            unpack(archive, payload, gpu)
            File(payload, "package.json").writeText(JSONObject().put("label", label).put("target", target)
                .put("gpu", gpu.name).put("sha256", id).toString())
            Files.move(payload.toPath(), File(root, id).toPath(), ATOMIC_MOVE)
            return checkNotNull(find(id))
        } finally {
            stage.deleteRecursively()
        }
    }

    private fun unpack(archive: File, output: File, gpu: MesaGpu) {
        var icd: JSONObject? = null
        val library = File(output, gpu.library)
        TarArchiveInputStream(GZIPInputStream(archive.inputStream().buffered())).use { tar ->
            var entries = 0
            var expanded = 0L
            while (true) {
                val entry = tar.nextEntry ?: break
                val path = entry.name.removePrefix("./")
                expanded += entry.size
                require(++entries <= 4096 && expanded in 0..(512L * 1024 * 1024)) { "驱动归档展开大小异常" }
                require(!path.startsWith('/') && path.split('/').none { it == ".." }) { "无效的驱动归档路径" }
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
        require(library.isFile) { "归档缺少 ${gpu.library}" }
        val elf = library.inputStream().use { it.readNBytes(20) }
        require(elf.size == 20 && elf[0] == 0x7f.toByte() && elf.copyOfRange(1, 7)
            .contentEquals(byteArrayOf(69, 76, 70, 2, 1, 1)) && elf[16] == 3.toByte() &&
            elf[17] == 0.toByte() && elf[18] == 183.toByte() && elf[19] == 0.toByte()) { "驱动须为 ARM64 ELF 共享库" }
        val manifest = checkNotNull(icd) { "归档缺少 ${gpu.manifest}" }
        val driver = manifest.getJSONObject("ICD")
        require(driver.getString("library_path").substringAfterLast('/') == gpu.library) { "ICD 指向其他库" }
        driver.put("library_path", "${MesaInstall.guestDirectory}/${gpu.library}")
        File(output, "driver.json").writeText(manifest.toString())
        library.setReadable(true, false)
        File(output, "driver.json").setReadable(true, false)
    }

    private fun <T> open(url: String, consume: (InputStream) -> T): T {
        var uri = URI(url)
        repeat(6) {
            require(uri.scheme == "https" && uri.userInfo == null && uri.port == -1 && uri.host in allowedHosts) {
                "不受支持的 LFDev 下载地址"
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
                    require(status == 200) { "LFDev 发布服务返回 HTTP $status" }
                    return connection.inputStream.use(consume)
                }
            } finally {
                connection.disconnect()
            }
        }
        error("LFDev 下载重定向次数过多")
    }

    companion object {
        const val URL_API = "https://api.github.com/repos/lfdevs/mesa-for-android-container/releases?per_page=30"
        private const val COMPRESSED_LIMIT = 128L * 1024 * 1024
        private val allowedHosts = setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
        fun validId(value: String) = value.matches(Regex("[0-9a-f]{64}"))
        fun validTarget(value: String) = value.matches(Regex("[a-z][a-z0-9.]{0,23}(_[a-z0-9.]{1,24})?"))
    }
}
