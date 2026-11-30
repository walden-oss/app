package local.workspace.store

import local.workspace.R
import local.workspace.tr
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal enum class RootfsSource(val id: String, val label: String, val host: String) {
    Fedora("fedora", "Fedora", "registry.fedoraproject.org"),
    Alpine("alpine", "Alpine", "dl-cdn.alpinelinux.org"),
    Ubuntu("ubuntu", "Ubuntu", "cdimage.ubuntu.com"),

    ;

    val hosts get() = if (this == Fedora) setOf(host, "cdn.registry.fedoraproject.org") else setOf(host)
}

internal data class RootfsRelease(
    val distroId: String, val label: String, val version: String, val url: String, val digest: String, val size: Long?,
    val hosts: Set<String>,
) {
    constructor(source: RootfsSource, version: String, url: String, digest: String, size: Long?) :
        this(source.id, source.label, version, url, digest, size, source.hosts)

    val name get() = "$label $version"
}

internal class RootfsDepot(private val cache: File) {
    fun catalog(source: RootfsSource): List<RootfsRelease> = when (source) {
        RootfsSource.Alpine -> alpine()
        RootfsSource.Ubuntu -> ubuntu()
        RootfsSource.Fedora -> fedora()
    }

    fun <T> download(release: RootfsRelease, progress: (Long, Long?) -> Unit, verifying: () -> Unit = {},
                     install: (InputStream) -> T): T {
        val temporary = File.createTempFile("rootfs-", ".tar.gz", cache)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = connection(release.hosts, release.label, release.url) { input, length ->
                val total = release.size ?: length.takeIf { it > 0 }
                require(total == null || total in 1..downloadLimit) { tr(R.string.workspace_rootfs_archive_limit) }
                var count = 0L
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val lengthRead = input.read(buffer)
                        if (lengthRead < 0) break
                        count += lengthRead
                        require(count <= (total ?: downloadLimit)) { tr(R.string.workspace_rootfs_archive_limit) }
                        digest.update(buffer, 0, lengthRead)
                        output.write(buffer, 0, lengthRead)
                        progress(count, total)
                    }
                }
                require(total == null || count == total) { tr(R.string.workspace_rootfs_incomplete) }
                count
            }
            verifying()
            require(bytes > 0 && hex(digest.digest()) == release.digest) { tr(R.string.workspace_rootfs_checksum) }
            return temporary.inputStream().buffered().use(install)
        } finally {
            temporary.delete()
        }
    }

    private fun alpine(): List<RootfsRelease> {
        val source = RootfsSource.Alpine
        val host = "https://${source.host}/alpine"
        fun branch(name: String): RootfsRelease {
            val base = "$host/$name/releases/aarch64/"
            val archive = Regex("(?m)^  file: (alpine-minirootfs-([0-9]+\\.[0-9]+\\.[0-9]+)-aarch64\\.tar\\.gz)$")
                .find(text(source, base + "latest-releases.yaml")) ?: error(tr(R.string.workspace_rootfs_no_arm64))
            val file = archive.groupValues[1]
            val checksum = checksumPattern.find(text(source, base + file + ".sha256"))?.value
                ?: error(tr(R.string.workspace_rootfs_checksum))
            return RootfsRelease(source, archive.groupValues[2], base + file, checksum, null)
        }
        val latest = branch("latest-stable")
        val parts = latest.version.split('.')
        val prior = (parts[1].toInt() - 1).takeIf { it >= 0 }
        val previous = prior?.let { optional { branch("v${parts[0]}.$it") } }
        return listOfNotNull(latest, previous)
    }

    private fun ubuntu(): List<RootfsRelease> {
        val source = RootfsSource.Ubuntu
        val index = "https://${source.host}/ubuntu-base/releases/"
        val versions = Regex("href=\"([0-9]{2}\\.04)/\"").findAll(text(source, index))
            .map { it.groupValues[1] }.distinct().sortedDescending().take(3).toList()
        val checksum = Regex("(?m)^([a-f0-9]{64}) +\\*?(ubuntu-base-([0-9.]+)-base-arm64\\.tar\\.gz)$")
        return versions.mapNotNull { version ->
            optional {
                val base = "$index$version/release/"
                checksum.findAll(text(source, base + "SHA256SUMS"))
                    .maxByOrNull { it.groupValues[3].split('.').getOrNull(2)?.toIntOrNull() ?: 0 }
                    ?.let { RootfsRelease(source, it.groupValues[3], base + it.groupValues[2], it.groupValues[1], null) }
            }
        }
    }

    private fun fedora(): List<RootfsRelease> {
        val source = RootfsSource.Fedora
        val registry = "https://${source.host}/v2/fedora"
        fun manifest(reference: String) = document(source, "$registry/manifests/$reference", manifestTypes)
        fun image(tag: String): RootfsRelease {
            val index = manifest(tag).getJSONArray("manifests")
            val arm = (0 until index.length()).asSequence().map(index::getJSONObject).first {
                val platform = it.optJSONObject("platform")
                platform?.optString("architecture") == "arm64" && platform.optString("os") == "linux"
            }
            val reply = verifiedDocument(source, "$registry/manifests", arm, manifestTypes)
            val layers = reply.getJSONArray("layers")
            require(layers.length() == 1) { tr(R.string.workspace_rootfs_format, source.label) }
            val layer = layers.getJSONObject(0)
            require(layer.getString("mediaType") in gzipLayerTypes) { tr(R.string.workspace_rootfs_format, source.label) }
            val config = verifiedDocument(source, "$registry/blobs", reply.getJSONObject("config"))
            require(config.getString("architecture") == "arm64" && config.getString("os") == "linux")
            val version = config.getJSONObject("config").getJSONObject("Labels").getString("org.opencontainers.image.version")
            require(version.matches(Regex("[0-9]{2,3}")))
            val digest = digest(layer)
            val size = layer.getLong("size")
            require(size in 1..downloadLimit) { tr(R.string.workspace_rootfs_archive_limit) }
            return RootfsRelease(source, version, "$registry/blobs/$digest", digest.substringAfter(':'), size)
        }
        val latest = image("latest")
        return listOfNotNull(latest, optional { image((latest.version.toInt() - 1).toString()) })
            .distinctBy { it.version }
    }

    private fun verifiedDocument(source: RootfsSource, base: String, item: JSONObject,
                                 accept: String? = null): JSONObject {
        val digest = digest(item)
        val data = small(source, "$base/$digest", accept)
        require(data.size.toLong() == item.getLong("size") &&
            hex(MessageDigest.getInstance("SHA-256").digest(data)) == digest.substringAfter(':')) {
            tr(R.string.workspace_rootfs_checksum)
        }
        return JSONObject(data.toString(Charsets.UTF_8))
    }

    private fun digest(item: JSONObject) = item.getString("digest").also {
        require(it.matches(Regex("sha256:[a-f0-9]{64}"))) { tr(R.string.workspace_rootfs_checksum) }
    }

    private fun document(source: RootfsSource, url: String, accept: String) = JSONObject(text(source, url, accept))
    private fun text(source: RootfsSource, url: String, accept: String? = null) =
        small(source, url, accept).toString(Charsets.UTF_8)

    private fun small(source: RootfsSource, url: String, accept: String?) =
        connection(source.hosts, source.label, url, accept) { input, _ ->
            input.readNBytes(1024 * 1024 + 1).also {
                require(it.size <= 1024 * 1024) { tr(R.string.workspace_rootfs_catalog_error) }
            }
        }

    private fun <T> connection(hosts: Set<String>, label: String, url: String, accept: String? = null,
                               read: (InputStream, Long) -> T): T {
        var uri = URI(url)
        repeat(5) {
            require(uri.scheme == "https" && uri.host in hosts && uri.userInfo == null && uri.port in setOf(-1, 443)) {
                tr(R.string.workspace_rootfs_host)
            }
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12000
                connection.readTimeout = 15000
                connection.setRequestProperty("User-Agent", "Wayland-Workspace")
                if (accept != null) connection.setRequestProperty("Accept", accept)
                when (val code = connection.responseCode) {
                    301, 302, 303, 307, 308 -> uri = uri.resolve(checkNotNull(connection.getHeaderField("Location")))
                    200 -> return connection.inputStream.use { read(it, connection.contentLengthLong) }
                    else -> error(tr(R.string.workspace_rootfs_http, label, code))
                }
            } finally {
                connection.disconnect()
            }
        }
        error(tr(R.string.workspace_rootfs_host))
    }

    private inline fun <T> optional(load: () -> T): T? = try { load() } catch (error: Exception) {
        if (error is InterruptedException || Thread.currentThread().isInterrupted) throw error
        null
    }

    private companion object {
        const val downloadLimit = 512L * 1024 * 1024
        val checksumPattern = Regex("^[a-f0-9]{64}")
        val gzipLayerTypes = setOf("application/vnd.oci.image.layer.v1.tar+gzip",
            "application/vnd.docker.image.rootfs.diff.tar.gzip")
        const val manifestTypes = "application/vnd.oci.image.index.v1+json, application/vnd.oci.image.manifest.v1+json, " +
            "application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.docker.distribution.manifest.v2+json"
        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    }
}
