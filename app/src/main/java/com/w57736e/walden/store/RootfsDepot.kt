package com.w57736e.walden.store

import com.w57736e.walden.R
import com.w57736e.walden.model.GuestArchitecture
import com.w57736e.walden.tr
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

private const val linuxContainers = "images.linuxcontainers.org"

internal enum class RootfsSource(val id: String, val label: String, val host: String = linuxContainers) {
    Fedora("fedora", "Fedora", "registry.fedoraproject.org"),
    Alpine("alpine", "Alpine", "dl-cdn.alpinelinux.org"),
    Ubuntu("ubuntu", "Ubuntu", "cdimage.ubuntu.com"),
    Debian("debian", "Debian"),
    ArchArm("archlinux", "Arch Linux ARM"),
    OpenSuse("opensuse", "openSUSE"),
    Void("void", "Void Linux", "repo-default.voidlinux.org"),
    Devuan("devuan", "Devuan"),
    AlmaLinux("almalinux", "AlmaLinux"),
    RockyLinux("rockylinux", "Rocky Linux"),
    CentOs("centos", "CentOS Stream"),

    ;

    val hosts get() = if (this == Fedora) setOf(host, "cdn.registry.fedoraproject.org") else setOf(host)
}

internal data class RootfsRelease(
    val distroId: String, val label: String, val version: String, val url: String, val digest: String, val size: Long?,
    val hosts: Set<String>, val architecture: GuestArchitecture = GuestArchitecture.ARM64,
) {
    constructor(source: RootfsSource, version: String, url: String, digest: String, size: Long?) :
        this(source.id, source.label, version, url, digest, size, source.hosts, GuestArchitecture.host)

    val name get() = "$label $version"
    fun encode() = JSONObject().put("distro", distroId).put("label", label).put("version", version)
        .put("url", url).put("digest", digest).put("size", size).put("hosts", JSONArray(hosts.toList()))
        .put("architecture", architecture.nameOnLinux)

    companion object {
        fun decode(json: JSONObject): RootfsRelease {
            val hosts = json.getJSONArray("hosts")
            return RootfsRelease(json.getString("distro"), json.getString("label"), json.getString("version"),
                json.getString("url"), json.getString("digest"), json.optLong("size").takeIf { it > 0 },
                List(hosts.length()) { hosts.getString(it) }.toSet(),
                GuestArchitecture.entries.first { it.nameOnLinux == json.optString("architecture", "aarch64") })
        }
    }
}

internal class RootfsDepot {
    private var streamProducts: JSONObject? = null
    private val native = GuestArchitecture.host
    private val debianArch = when (native) {
        GuestArchitecture.ARM64 -> "arm64"
        GuestArchitecture.ARM -> "armhf"
        GuestArchitecture.X86 -> "i386"
        GuestArchitecture.X86_64 -> "amd64"
        GuestArchitecture.RISCV64 -> "riscv64"
    }

    fun catalog(source: RootfsSource, refresh: Boolean = false): List<RootfsRelease> = when (source) {
        RootfsSource.Alpine -> alpine()
        RootfsSource.Ubuntu -> ubuntu()
        RootfsSource.Fedora -> fedora()
        RootfsSource.Void -> void()
        else -> fromLinuxContainers(source, refresh)
    }

    fun acquire(images: RootfsImages, image: RootfsImage,
                progress: (Long, Long?) -> Unit, verifying: () -> Unit): File {
        val archive = images.archive(image)
        if (archive.isFile) {
            progress(archive.length(), archive.length())
            if (matches(archive, image)) {
                verifying()
                return archive
            }
            require(image.remote != null) { tr(R.string.workspace_rootfs_checksum) }
            check(archive.delete())
        }
        val release = requireNotNull(image.remote) { tr(R.string.workspace_reset_archive_unavailable) }
        val part = images.partial(image)
        val knownSize = image.size
        if (part.length() > (knownSize ?: downloadLimit)) check(part.delete())
        val hadPartial = part.length() > 0
        if (!hadPartial || knownSize != part.length()) transfer(release, part, progress)
        verifying()
        if (!matches(part, image)) {
            check(part.delete())
            if (!hadPartial) error(tr(R.string.workspace_rootfs_checksum))
            transfer(release, part, progress)
            if (!matches(part, image)) {
                part.delete()
                error(tr(R.string.workspace_rootfs_checksum))
            }
        }
        java.nio.file.Files.move(part.toPath(), archive.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        return archive
    }

    private fun matches(file: File, image: RootfsImage): Boolean {
        if (file.length() == 0L || image.size?.let { it != file.length() } == true) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val bytes = ByteArray(65536)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val count = input.read(bytes)
                if (count < 0) break
                digest.update(bytes, 0, count)
            }
        }
        return digest.digest().hex() == image.digest
    }

    private fun transfer(release: RootfsRelease, part: File, progress: (Long, Long?) -> Unit) {
        val offset = part.length()
        fun request(from: Long): Boolean = connect(release.hosts, release.url,
            headers = if (from > 0) mapOf("Range" to "bytes=$from-", "Accept-Encoding" to "identity") else
                mapOf("Accept-Encoding" to "identity")) { connection, code ->
            if (code == 416 && from > 0) return@connect false
            require(code == 200 || (code == 206 && from > 0)) {
                tr(R.string.workspace_rootfs_http, release.label, code)
            }
            val start = if (code == 206) from else 0L
            val bodySize = connection.contentLengthLong.takeIf { it >= 0 }
            val total = if (code == 206) {
                val range = connection.getHeaderField("Content-Range") ?: return@connect false
                val size = range.substringAfterLast('/').toLongOrNull() ?: return@connect false
                if (from !in 1 until size || range != "bytes $from-${size - 1}/$size" ||
                    (release.size != null && release.size != size) ||
                    (bodySize != null && bodySize != size - from)) return@connect false
                size
            } else release.size ?: bodySize
            require(total == null || total in 1..downloadLimit) { tr(R.string.workspace_rootfs_archive_limit) }
            var count = start
            progress(count, total)
            val input = connection.inputStream
            input.use {
                part.outputStreamMatchingOffset(start).buffered().use { output ->
                    val bytes = ByteArray(65536)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val length = input.read(bytes)
                        if (length < 0) break
                        count += length
                        require(count <= (total ?: downloadLimit)) { tr(R.string.workspace_rootfs_archive_limit) }
                        output.write(bytes, 0, length)
                        progress(count, total)
                    }
                }
            }
            require(total == null || count == total) { tr(R.string.workspace_rootfs_incomplete) }
            true
        }
        if (!request(offset)) check(request(0))
    }

    private fun File.outputStreamMatchingOffset(offset: Long) = java.io.FileOutputStream(this, offset > 0)

    private fun alpine(): List<RootfsRelease> {
        val source = RootfsSource.Alpine
        val host = "https://${source.host}/alpine"
        val arch = when (native) {
            GuestArchitecture.ARM -> "armv7"
            GuestArchitecture.X86 -> "x86"
            else -> native.nameOnLinux
        }
        fun branch(name: String): RootfsRelease {
            val base = "$host/$name/releases/$arch/"
            val archive = Regex("""(?m)^  file: (alpine-minirootfs-([0-9]+\.[0-9]+\.[0-9]+)-$arch\.tar\.gz)$""")
                .find(text(source, base + "latest-releases.yaml")) ?: error(tr(R.string.workspace_rootfs_unavailable_arch))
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
        if (native == GuestArchitecture.X86) return emptyList()
        val source = RootfsSource.Ubuntu
        val index = "https://${source.host}/ubuntu-base/releases/"
        val versions = Regex("href=\"([0-9]{2}\\.04)/\"").findAll(text(source, index))
            .map { it.groupValues[1] }.distinct().sortedDescending().take(3).toList()
        val checksum = Regex("""(?m)^([a-f0-9]{64}) +\*?(ubuntu-base-([0-9.]+)-base-$debianArch\.tar\.gz)$""")
        return versions.mapNotNull { version ->
            optional {
                val base = "$index$version/release/"
                checksum.findAll(text(source, base + "SHA256SUMS"))
                    .maxByOrNull { it.groupValues[3].split('.').getOrNull(2)?.toIntOrNull() ?: 0 }
                    ?.let { RootfsRelease(source, it.groupValues[3], base + it.groupValues[2], it.groupValues[1], null) }
            }
        }
    }

    private fun void(): List<RootfsRelease> {
        val source = RootfsSource.Void
        val base = "https://${source.host}/live/"
        val voidChecksum = Regex("""(?m)^SHA256 \((void-${native.nameOnLinux}(-musl)?-ROOTFS-([0-9]{8})\.tar\.xz)\) = ([a-f0-9]{64})[ \t]*$""")
        val archives = voidChecksum.findAll(text(source, base + "current/sha256sum.txt")).toList()
        return listOf("", "-musl").mapNotNull { suffix ->
            val entry = archives.filter { it.groupValues[2] == suffix }.maxByOrNull { it.groupValues[3] }
                ?: return@mapNotNull null
            val (file, musl, date, sha) = entry.destructured
            val abi = if (musl.isEmpty()) "glibc" else "musl"
            val version = "${date.take(4)}-${date.substring(4, 6)}-${date.takeLast(2)} ($abi)"
            RootfsRelease(source, version, "$base$date/$file", sha, null)
        }
    }

    @Synchronized
    private fun products(source: RootfsSource, refresh: Boolean): JSONObject {
        if (!refresh) streamProducts?.let { return it }
        val listing = small(source, "https://${source.host}/streams/v1/images.json", null, limit = 4 * 1024 * 1024)
        val document = JSONObject(listing.toString(Charsets.UTF_8))
        require(document.optString("format") == "products:1.0") { tr(R.string.workspace_rootfs_catalog_error) }
        return document.getJSONObject("products").also { streamProducts = it }
    }

    private fun fromLinuxContainers(source: RootfsSource, refresh: Boolean): List<RootfsRelease> {
        val products = products(source, refresh)
        val releases = when (source) {
            RootfsSource.Debian -> listOf("trixie", "bookworm")
            RootfsSource.ArchArm -> listOf("current")
            RootfsSource.OpenSuse -> listOf("tumbleweed", "16.1", "16.0")
            RootfsSource.Devuan -> listOf("excalibur", "daedalus")
            RootfsSource.AlmaLinux, RootfsSource.RockyLinux -> listOf("10", "9", "8")
            RootfsSource.CentOs -> listOf("10-Stream", "9-Stream")
            else -> error("Linux Containers source required")
        }
        return releases.mapNotNull { release ->
            val product = products.optJSONObject("${source.id}:$release:$debianArch:default") ?: return@mapNotNull null
            if (product.optString("arch") != debianArch || product.optString("variant") != "default") return@mapNotNull null
            val builds = product.optJSONObject("versions") ?: return@mapNotNull null
            val artifact = builds.keys().asSequence().filter(streamBuild::matches).sortedDescending().firstNotNullOfOrNull { build ->
                val file = builds.optJSONObject(build)?.optJSONObject("items")?.optJSONObject("root.tar.xz")
                    ?: return@firstNotNullOfOrNull null
                val path = "images/${source.id}/$release/$debianArch/default/$build/rootfs.tar.xz"
                if (file.optString("path") == path) file else null
            } ?: return@mapNotNull null
            val sha = artifact.optString("sha256").takeIf(checksumPattern::matches)
                ?: return@mapNotNull null
            val size = artifact.optLong("size").takeIf { it in 1..downloadLimit } ?: return@mapNotNull null
            val (id, shown) = when (source) {
                RootfsSource.ArchArm -> "archarm" to "Rolling"
                RootfsSource.OpenSuse -> if (release == "tumbleweed") "opensuse-tumbleweed" to "Tumbleweed"
                    else "opensuse-leap" to "Leap $release"
                RootfsSource.RockyLinux -> "rocky" to release
                RootfsSource.CentOs -> "centos" to release.substringBefore('-')
                else -> source.id to release
            }
            RootfsRelease(id, source.label, shown, "https://${source.host}/${artifact.getString("path")}", sha, size, source.hosts, native)
        }
    }

    private fun fedora(): List<RootfsRelease> {
        if (native.bits != 2) return emptyList()
        val source = RootfsSource.Fedora
        val registry = "https://${source.host}/v2/fedora"
        fun manifest(reference: String) = document(source, "$registry/manifests/$reference", manifestTypes)
        fun image(tag: String): RootfsRelease {
            val index = manifest(tag).getJSONArray("manifests")
            val target = (0 until index.length()).asSequence().map(index::getJSONObject).first {
                val platform = it.optJSONObject("platform")
                platform?.optString("architecture") == debianArch && platform.optString("os") == "linux"
            }
            val reply = verifiedDocument(source, "$registry/manifests", target, manifestTypes)
            val layers = reply.getJSONArray("layers")
            require(layers.length() == 1) { tr(R.string.workspace_rootfs_format, source.label) }
            val layer = layers.getJSONObject(0)
            require(layer.getString("mediaType") in gzipLayerTypes) { tr(R.string.workspace_rootfs_format, source.label) }
            val config = verifiedDocument(source, "$registry/blobs", reply.getJSONObject("config"))
            require(config.getString("architecture") == debianArch && config.getString("os") == "linux")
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

    private fun small(source: RootfsSource, url: String, accept: String?, limit: Int = 1024 * 1024) =
        connection(source.hosts, source.label, url, accept) { input, _ ->
            input.readNBytes(limit + 1).also {
                require(it.size <= limit) { tr(R.string.workspace_rootfs_catalog_error) }
            }
        }

    private fun <T> connection(hosts: Set<String>, label: String, url: String, accept: String? = null,
                               read: (InputStream, Long) -> T): T =
        connect(hosts, url, if (accept == null) emptyMap() else mapOf("Accept" to accept)) { connection, code ->
            check(code == 200) { tr(R.string.workspace_rootfs_http, label, code) }
            connection.inputStream.use { read(it, connection.contentLengthLong) }
        }

    private fun <T> connect(hosts: Set<String>, url: String, headers: Map<String, String>,
                            read: (HttpsURLConnection, Int) -> T): T {
        val origin = URI(url)
        val streamArchive = linuxContainers in hosts && origin.host == linuxContainers &&
            origin.path.startsWith("/images/")
        var uri = origin
        repeat(5) {
            val mirror = streamArchive && uri.rawPath == origin.rawPath &&
                (uri.host?.endsWith(".$linuxContainers") == true || uri.host in streamMirrors)
            require(uri.scheme == "https" && (uri.host in hosts || mirror) && uri.userInfo == null &&
                uri.port in setOf(-1, 443)) {
                tr(R.string.workspace_rootfs_host)
            }
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12000
                connection.readTimeout = 15000
                connection.setRequestProperty("User-Agent", "Wayland-Workspace")
                headers.forEach(connection::setRequestProperty)
                when (val code = connection.responseCode) {
                    301, 302, 303, 307, 308 -> uri = uri.resolve(checkNotNull(connection.getHeaderField("Location")))
                    else -> return read(connection, code)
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
        val streamBuild = Regex("[0-9]{8}_[0-9]{2}:[0-9]{2}")
        val streamMirrors = setOf(
            "fra1lxdmirror01.do.letsbuildthe.cloud", "sgp1lxdmirror01.do.letsbuildthe.cloud",
            "blr1lxdmirror01.do.letsbuildthe.cloud", "syd1lxdmirror01.do.letsbuildthe.cloud",
            "sfo3lxdmirror01.do.letsbuildthe.cloud", "lxd-images.server1.bg",
        )
        val gzipLayerTypes = setOf("application/vnd.oci.image.layer.v1.tar+gzip",
            "application/vnd.docker.image.rootfs.diff.tar.gzip")
        const val manifestTypes = "application/vnd.oci.image.index.v1+json, application/vnd.oci.image.manifest.v1+json, " +
            "application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.docker.distribution.manifest.v2+json"
        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    }
}
