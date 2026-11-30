package local.workspace.store

import local.workspace.R
import local.workspace.tr

import android.system.Os
import android.os.Process
import android.util.AtomicFile
import local.workspace.model.Distribution
import local.workspace.model.ExternalRootfs
import local.workspace.model.GuestRelease
import local.workspace.model.Settings
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.FileSystemException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.util.UUID
import java.util.zip.GZIPInputStream

internal class WorkspaceStore(files: File) {
    private val settingsFile = AtomicFile(File(files, "workspace.json"))
    private val oldProfiles = File(files, "profiles.json")
    private val distros = File(files, "distros").apply { mkdirs() }
    private val selection = AtomicFile(File(files, "selected-distro"))
    private val sessionLog = AtomicFile(File(files, "last-session.log"))

    fun lastLog(): String = runCatching { sessionLog.readFully().toString(Charsets.UTF_8).takeLast(30000) }
        .getOrDefault("")

    fun saveLog(text: String) {
        val output = sessionLog.startWrite()
        try {
            output.write(text.toByteArray(Charsets.UTF_8))
            sessionLog.finishWrite(output)
        } catch (error: Exception) {
            sessionLog.failWrite(output)
            throw error
        }
    }

    private fun settingsRecord(): JSONObject {
        if (settingsFile.baseFile.isFile || File(settingsFile.baseFile.path + ".bak").isFile)
            return JSONObject(settingsFile.readFully().toString(Charsets.UTF_8))
        if (!oldProfiles.isFile || oldProfiles.length() > 524288) return Settings().encode()
        val profiles = JSONObject(oldProfiles.readText()).getJSONArray("profiles")
        require(profiles.length() in 1..500)
        return Settings(retainedProbeProfiles = List(profiles.length()) { profiles.getJSONObject(it).toString() }).encode()
    }

    fun settings(distribution: Distribution? = null): Settings {
        val record = settingsRecord()
        val override = distribution?.let { record.optJSONObject("distributionSettings")?.optJSONObject(it.id) }
        if (override != null) for (key in distributionKeys) {
            override.opt(key)?.let { record.put(key, it) }
        }
        return Settings.decode(record)
    }

    @Synchronized
    fun save(settings: Settings, distribution: Distribution?) {
        val previous = settingsRecord()
        val distributions = previous.optJSONObject("distributionSettings") ?: JSONObject()
        val record = settings.validate().encode()
        if (distribution != null) {
            val defaults = Settings.decode(previous).encode()
            val chosen = JSONObject()
            for (key in distributionKeys) {
                chosen.put(key, record.get(key))
                record.put(key, defaults.get(key))
            }
            distributions.put(distribution.id, chosen)
        }
        record.put("distributionSettings", distributions)
        val output = settingsFile.startWrite()
        try {
            output.write(record.toString(2).toByteArray())
            settingsFile.finishWrite(output)
        } catch (error: Exception) {
            settingsFile.failWrite(output)
            throw error
        }
    }

    fun distributions(): List<Distribution> = distros.listFiles().orEmpty()
        .filter { validId(it.name) && File(it, "metadata.json").isFile }
        .map {
            val info = JSONObject(File(it, "metadata.json").readText())
            val external = info.optJSONObject("external")?.let { source ->
                ExternalRootfs(source.getString("path"), source.getString("user"), source.getInt("uid"), source.getString("home"),
                    GuestRelease.decode(source.optJSONObject("release")))
            }
            val release = if (external != null) external.release else GuestRelease.read(File(it, "rootfs"))
            Distribution(it.name, info.getString("name"), external, release)
        }
        .sortedBy { it.name.lowercase() }

    fun selected(distributions: List<Distribution>): Distribution? {
        val id = runCatching { selection.readFully().toString(Charsets.UTF_8) }.getOrNull()
        return distributions.firstOrNull { it.id == id } ?: distributions.firstOrNull()
    }

    fun select(distribution: Distribution) {
        val output = selection.startWrite()
        try {
            output.write(distribution.id.toByteArray(Charsets.UTF_8))
            selection.finishWrite(output)
        } catch (error: Exception) {
            selection.failWrite(output)
            throw error
        }
    }

    fun rootfs(distribution: Distribution): File {
        require(validId(distribution.id))
        distribution.external?.let { return File(it.path) }
        return File(distros, "${distribution.id}/rootfs").also { require(Files.isDirectory(it.toPath(), NOFOLLOW_LINKS)) }
    }

    @Synchronized
    fun attach(name: String, source: ExternalRootfs): Distribution {
        require(name.isNotBlank() && name.trim().length <= 80) { tr(R.string.text_distribution_name_must_be_1_to_80_characters) }
        val current = distributions().firstOrNull { row ->
            row.external?.let { it.path == source.path && it.user == source.user } == true
        }
        val entry = Distribution(current?.id ?: UUID.randomUUID().toString(), name.trim(), source)
        val directory = File(distros, entry.id).apply { mkdirs() }
        val metadata = AtomicFile(File(directory, "metadata.json"))
        val output = metadata.startWrite()
        try {
            val data = JSONObject().put("name", entry.name).put("external", JSONObject()
                .put("path", source.path).put("user", source.user).put("uid", source.uid).put("home", source.home)
                .put("release", source.release?.encode()))
            output.write(data.toString().toByteArray(Charsets.UTF_8))
            metadata.finishWrite(output)
        } catch (error: Exception) {
            metadata.failWrite(output)
            throw error
        }
        return entry
    }

    fun import(name: String, archive: InputStream, expected: RootfsSource? = null,
               nameservers: List<String> = emptyList()): Distribution {
        require(name.isNotBlank() && name.length <= 80) { tr(R.string.text_distribution_name_must_be_1_to_80_characters) }
        val id = UUID.randomUUID().toString()
        val stage = Files.createTempDirectory(distros.toPath(), ".import-")
        try {
            val root = Files.createDirectory(stage.resolve("rootfs"))
            extract(archive, root)
            for (directory in listOf("dev", "tmp", "proc", "root")) {
                val path = root.resolve(directory)
                if (!Files.exists(path, NOFOLLOW_LINKS)) Files.createDirectory(path)
                require(Files.isDirectory(path, NOFOLLOW_LINKS)) { tr(R.string.text_1_must_be_a_directory, directory) }
            }
            require(listOf("bin/sh", "usr/bin/sh", "bin/bash", "usr/bin/bash").any {
                Files.exists(root.resolve(it), NOFOLLOW_LINKS)
            }) { tr(R.string.text_archive_does_not_contain_a_linux_shell) }
            val release = GuestRelease.read(root.toFile())
            require(expected == null || release?.id == expected.id) { "Downloaded archive does not match its distribution" }
            if (nameservers.isNotEmpty()) configureDns(root, nameservers)
            installGuestIdentity(root)
            Files.write(stage.resolve("metadata.json"), JSONObject().put("name", name.trim()).toString().toByteArray())
            Files.move(stage, distros.toPath().resolve(id), ATOMIC_MOVE)
            return Distribution(id, name.trim(), release = release)
        } finally {
            if (Files.exists(stage, NOFOLLOW_LINKS)) {
                Files.walk(stage).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
            }
        }
    }

    private fun configureDns(root: Path, nameservers: List<String>) {
        val etc = root.resolve("etc")
        if (!Files.isDirectory(etc, NOFOLLOW_LINKS)) return
        val resolv = etc.resolve("resolv.conf")
        if (Files.isSymbolicLink(resolv)) Files.delete(resolv)
        if (!Files.exists(resolv, NOFOLLOW_LINKS) ||
            (Files.isRegularFile(resolv, NOFOLLOW_LINKS) && Files.size(resolv) == 0L)) {
            Files.writeString(resolv, nameservers.joinToString("\n", postfix = "\n") { "nameserver $it" })
        }
    }

    private fun installGuestIdentity(root: Path) {
        val directory = root.resolve("etc")
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return
        val uid = Process.myUid()
        val account = "workspace-$uid"
        val passwd = directory.resolve("passwd")
        val group = directory.resolve("group")
        if (Files.isRegularFile(passwd, NOFOLLOW_LINKS)) {
            val entries = Files.readAllLines(passwd)
            if (entries.none { it.split(':').getOrNull(2) == uid.toString() })
                Files.write(passwd, entries + "$account:x:$uid:$uid:Workspace Guest:/root:/bin/sh")
        }
        if (Files.isRegularFile(group, NOFOLLOW_LINKS)) {
            val entries = Files.readAllLines(group)
            if (entries.none { it.split(':').getOrNull(2) == uid.toString() })
                Files.write(group, entries + "$account:x:$uid:")
        }
    }

    private fun extract(archive: InputStream, root: Path) {
        val source = BufferedInputStream(archive)
        source.mark(2)
        val gzip = source.read() == 0x1f && source.read() == 0x8b
        source.reset()
        val pendingLinks = mutableListOf<Pair<Path, Path>>()
        var files = 0
        var expanded = 0L
        TarArchiveInputStream(if (gzip) GZIPInputStream(source) else source).use { tar ->
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val entry = tar.nextEntry ?: break
                if (entry.name == "." || entry.name == "./") continue
                require(++files <= 300000 && entry.size in 0..(4L * 1024 * 1024 * 1024 - expanded)) {
                    "Root filesystem archive exceeds the unpacked size limit"
                }
                expanded += entry.size
                val destination = entryPath(root, entry.name)
                safeParents(root, destination.parent)
                when {
                    entry.isDirectory -> {
                        if (!Files.exists(destination, NOFOLLOW_LINKS)) Files.createDirectory(destination)
                        require(Files.isDirectory(destination, NOFOLLOW_LINKS)) { tr(R.string.text_another_archive_entry_occupies_this_directory) }
                    }
                    entry.isSymbolicLink -> Files.createSymbolicLink(destination, Path.of(entry.linkName))
                    entry.isLink -> pendingLinks += destination to entryPath(root, entry.linkName)
                    entry.isFile -> {
                        Files.newOutputStream(destination, java.nio.file.StandardOpenOption.CREATE_NEW,
                            java.nio.file.StandardOpenOption.WRITE).use { tar.copyTo(it) }
                        Os.chmod(destination.toString(), (entry.mode and 0x1ff) or 0x180)
                    }
                }
            }
        }
        for ((destination, origin) in pendingLinks) {
            safeParents(root, destination.parent)
            safeParents(root, origin.parent)
            require(Files.isRegularFile(origin, NOFOLLOW_LINKS)) { tr(R.string.text_invalid_hard_link_target) }
            try {
                Files.createLink(destination, origin)
            } catch (_: FileSystemException) {
                Files.copy(origin, destination, COPY_ATTRIBUTES)
            }
        }
    }

    private fun entryPath(root: Path, name: String): Path {
        val relative = Path.of(name)
        require(!relative.isAbsolute && relative.none { it.toString() == ".." }) { tr(R.string.text_archive_entry_escapes_the_root_filesystem) }
        return root.resolve(relative).normalize().also { require(it != root && it.startsWith(root)) }
    }

    private fun safeParents(root: Path, destination: Path) {
        var cursor = root
        for (element in root.relativize(destination)) {
            cursor = cursor.resolve(element)
            if (!Files.exists(cursor, NOFOLLOW_LINKS)) Files.createDirectory(cursor)
            require(Files.isDirectory(cursor, NOFOLLOW_LINKS)) { tr(R.string.text_archive_directory_traverses_a_symbolic_link) }
        }
    }

    private fun validId(id: String) = Regex("[a-z0-9-]{1,48}").matches(id)

    private companion object {
        val distributionKeys = listOf("runtime", "resolution", "refreshHz", "frameCapHz", "buffers", "acquireFence",
            "niriProgram", "niriConfig", "guestHome", "panvkIcd", "mesaEglVendor", "startNoctalia",
            "desktopAhb", "nestedDmaHeap", "guestEnvironment", "mesaPackage", "devices")
    }
}
