package local.workspace.store

import android.system.Os
import android.os.Process
import android.util.AtomicFile
import local.workspace.model.Distribution
import local.workspace.model.Settings
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID
import java.util.zip.GZIPInputStream

internal class WorkspaceStore(files: File) {
    private val settingsFile = AtomicFile(File(files, "workspace.json"))
    private val oldProfiles = File(files, "profiles.json")
    private val distros = File(files, "distros").apply { mkdirs() }

    fun settings(): Settings {
        if (settingsFile.baseFile.isFile || File(settingsFile.baseFile.path + ".bak").isFile)
            return Settings.decode(JSONObject(settingsFile.readFully().toString(Charsets.UTF_8)))
        if (!oldProfiles.isFile || oldProfiles.length() > 524288) return Settings()
        val profiles = JSONObject(oldProfiles.readText()).getJSONArray("profiles")
        require(profiles.length() in 1..500)
        return Settings(retainedProbeProfiles = List(profiles.length()) { profiles.getJSONObject(it).toString() })
    }

    @Synchronized
    fun save(settings: Settings) {
        val output = settingsFile.startWrite()
        try {
            output.write(settings.validate().encode().toString(2).toByteArray())
            settingsFile.finishWrite(output)
        } catch (error: Exception) {
            settingsFile.failWrite(output)
            throw error
        }
    }

    fun distributions(): List<Distribution> = distros.listFiles().orEmpty()
        .filter { validId(it.name) && File(it, "metadata.json").isFile }
        .map { Distribution(it.name, JSONObject(File(it, "metadata.json").readText()).getString("name")) }
        .sortedBy { it.name.lowercase() }

    fun rootfs(distribution: Distribution): File {
        require(validId(distribution.id))
        return File(distros, "${distribution.id}/rootfs").also { require(Files.isDirectory(it.toPath(), NOFOLLOW_LINKS)) }
    }

    fun import(name: String, archive: InputStream): Distribution {
        require(name.isNotBlank() && name.length <= 80) { "发行版名称须为 1 至 80 个字符" }
        val id = UUID.randomUUID().toString()
        val stage = Files.createTempDirectory(distros.toPath(), ".import-")
        try {
            val root = Files.createDirectory(stage.resolve("rootfs"))
            extract(archive, root)
            for (directory in listOf("dev", "tmp", "proc", "root")) {
                val path = root.resolve(directory)
                if (!Files.exists(path, NOFOLLOW_LINKS)) Files.createDirectory(path)
                require(Files.isDirectory(path, NOFOLLOW_LINKS)) { "$directory 须为目录" }
            }
            require(listOf("bin/sh", "usr/bin/sh", "bin/bash", "usr/bin/bash").any {
                Files.exists(root.resolve(it), NOFOLLOW_LINKS)
            }) { "此归档未包含 Linux 根文件系统的 shell" }
            installGuestIdentity(root)
            Files.write(stage.resolve("metadata.json"), JSONObject().put("name", name.trim()).toString().toByteArray())
            Files.move(stage, distros.toPath().resolve(id), ATOMIC_MOVE)
            return Distribution(id, name.trim())
        } finally {
            if (Files.exists(stage, NOFOLLOW_LINKS)) {
                Files.walk(stage).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
            }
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
        TarArchiveInputStream(if (gzip) GZIPInputStream(source) else source).use { tar ->
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val entry = tar.nextEntry ?: break
                if (entry.name == "." || entry.name == "./") continue
                val destination = entryPath(root, entry.name)
                safeParents(root, destination.parent)
                when {
                    entry.isDirectory -> {
                        if (!Files.exists(destination, NOFOLLOW_LINKS)) Files.createDirectory(destination)
                        require(Files.isDirectory(destination, NOFOLLOW_LINKS)) { "目录被其他条目覆盖" }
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
            require(Files.isRegularFile(origin, NOFOLLOW_LINKS)) { "无效的硬链接目标" }
            Files.createLink(destination, origin)
        }
    }

    private fun entryPath(root: Path, name: String): Path {
        val relative = Path.of(name)
        require(!relative.isAbsolute && relative.none { it.toString() == ".." }) { "归档条目越出 rootfs" }
        return root.resolve(relative).normalize().also { require(it != root && it.startsWith(root)) }
    }

    private fun safeParents(root: Path, destination: Path) {
        var cursor = root
        for (element in root.relativize(destination)) {
            cursor = cursor.resolve(element)
            if (!Files.exists(cursor, NOFOLLOW_LINKS)) Files.createDirectory(cursor)
            require(Files.isDirectory(cursor, NOFOLLOW_LINKS)) { "归档目录经过符号链接" }
        }
    }

    private fun validId(id: String) = Regex("[a-z0-9-]{1,48}").matches(id)
}
