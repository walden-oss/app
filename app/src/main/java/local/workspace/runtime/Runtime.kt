package local.workspace.runtime

import local.workspace.R
import local.workspace.tr

import android.content.Context
import android.os.Process
import android.system.Os
import android.util.AtomicFile
import local.workspace.model.Distribution
import local.workspace.bridge.SystemBusBridge
import local.workspace.model.ExternalRootfs
import local.workspace.model.GuestRelease
import local.workspace.model.RuntimeMode
import java.io.Closeable
import java.io.File
import java.util.concurrent.TimeUnit

internal data class SessionRequest(
    val distribution: Distribution,
    val rootfs: File,
    val command: List<String> = listOf("/bin/sh", "-i"),
    val procSnapshot: File? = null,
    val desktop: DesktopSession? = null,
    val admin: Boolean = false,
    val systemBus: SystemBusBridge? = null,
    val workingDirectory: String = "/",
    val ordinaryUser: Boolean = false,
)

internal interface GuestEngine {
    val mode: RuntimeMode
    fun start(request: SessionRequest): ProcessBuilder
}

internal class ChrootEngine(private val context: Context) : GuestEngine {
    override val mode = RuntimeMode.Chroot
    private fun command(id: String, arguments: List<String>): String {
        val runner = File(context.applicationInfo.nativeLibraryDir, "libworkspace_isolate.so")
        return "exec " + (listOf(runner.path, context.packageName, id, Process.myUid().toString()) + arguments)
            .joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }
    }

    fun inspect(path: String, user: String): ExternalRootfs {
        val root = path.trim().trimEnd('/')
        val name = user.trim()
        require(root.startsWith("/data/local/") && !root.any(Char::isISOControl)) { tr(R.string.text_enter_the_absolute_root_filesystem_path_under_data_local) }
        require(Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}").matches(name)) { tr(R.string.text_enter_the_guest_username_from_etc_passwd) }
        val file = File.createTempFile("rootfs-", ".log", context.cacheDir)
        try {
            val process = ProcessBuilder("/system/bin/su", "-c", command("inspect", listOf("--inspect", "--rootfs", root, name)))
                .redirectErrorStream(true).redirectOutput(file).start()
            process.outputStream.close()
            if (!process.waitFor(25, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                error(tr(R.string.text_timed_out_waiting_for_root_permission))
            }
            val output = file.readLines()
            val result = output.firstOrNull { it.startsWith("WORKSPACE_ROOTFS\t") }?.split('\t')
            require(process.exitValue() == 0 && result?.size == 4) {
                output.lastOrNull(String::isNotBlank) ?: tr(R.string.text_root_authorization_is_required_to_read_this_root_filesystem)
            }
            val info = checkNotNull(result)
            val encoded = output.firstOrNull { it.startsWith("WORKSPACE_OS_RELEASE\t") }?.substringAfter('\t')
            val release = encoded?.let {
                runCatching { GuestRelease.parse(it.chunked(2).map { byte -> byte.toInt(16).toByte() }.toByteArray()
                    .toString(Charsets.UTF_8)) }.getOrNull()
            }
            return ExternalRootfs(root, name, info[1].toInt(), info[3], release)
        } finally {
            file.delete()
        }
    }

    override fun start(request: SessionRequest): ProcessBuilder {
        val arguments = buildList {
            request.distribution.external?.let { addAll(listOf("--rootfs", it.path, it.user)) }
            request.desktop?.let {
                add("--desktop=${it.storage.name}")
                if (it.useAhb) add("--ahb")
                if (it.wantsMali) add("--mali")
                if (it.wantsDmaHeap) add("--dma-heap")
                if (it.wantsKgsl) add("--kgsl")
                if (it.hasDevices) add("--host-bridge")
                it.driver?.let { driver -> add("--driver=${driver.id}") }
            }
            request.systemBus?.let { add("--system-state=${it.directory.name}") }
            if (request.admin) add("--admin")
            addAll(request.systemBus?.wrap(request.command) ?: request.command)
        }
        val pty = File(context.applicationInfo.nativeLibraryDir, "libworkspace_pty.so")
        return ProcessBuilder(pty.path, "--framed", "/system/bin/su", "-c", command(request.distribution.storageId, arguments))
            .redirectErrorStream(true)
    }
}

internal class PRootEngine(private val context: Context) : GuestEngine {
    override val mode = RuntimeMode.PRoot
    override fun start(request: SessionRequest): ProcessBuilder = build(request, interactive = true)

    fun provision(request: SessionRequest, tty: Boolean = false): ProcessBuilder = build(request, interactive = tty)

    private fun build(request: SessionRequest, interactive: Boolean): ProcessBuilder {
        require(!request.distribution.chrootOnly) { tr(R.string.text_this_root_filesystem_supports_chroot_only) }
        val bin = File(context.applicationInfo.nativeLibraryDir)
        val uid = Process.myUid()
        val arguments = buildList {
            if (interactive) addAll(listOf(File(bin, "libworkspace_pty.so").path, "--framed"))
            addAll(listOf(File(bin, "libworkspace_proot.so").path, "--kill-on-exit", "--sysvipc"))
            if (request.distribution.prootOnly) add("--link2symlink")
            add(if (request.ordinaryUser) "--change-id=$uid:$uid" else "-0")
            addAll(listOf("-r", request.rootfs.path, "-w", request.workingDirectory))
        }.toMutableList()
        // PRoot uses the application's Android credentials for PTY access.
        for (node in listOf("null", "zero", "random", "urandom", "tty", "ptmx", "pts")) {
            arguments += listOf("-b", "/dev/$node")
        }
        val shm = File(request.rootfs.parentFile, "shm")
        val sharedMemory = shm.takeIf { it.isDirectory || it.mkdir() }
        sharedMemory?.let { arguments += listOf("-b", "${it.path}:/dev/shm!") }
        arguments += mountTable(request.rootfs, sharedMemory)
        if (File("/proc/cpuinfo").canRead()) arguments += listOf("-b", "/proc/cpuinfo")
        if (File("/proc/self/fd").canRead()) {
            arguments += listOf("-b", "/proc/self/fd:/dev/fd!", "-b", "/proc/self/fd:/proc/self/fd!")
            for ((index, name) in listOf("stdin", "stdout", "stderr").withIndex()) {
                arguments += listOf("-b", "/proc/self/fd/$index:/dev/$name!")
            }
        }
        request.procSnapshot?.listFiles()?.forEach { file ->
            arguments += listOf("-b", "${file.path}:/proc/${file.name}")
        }
        request.desktop?.let {
            arguments += listOf("-b", "${it.storage.path}:/run/user/0!",
                "-b", "${it.storage.path}/.X11-unix:/tmp/.X11-unix!")
            if (it.hasDevices) arguments += listOf("-b", "${it.storage.path}/workspace-host:/tmp/workspace-host!")
        }
        request.systemBus?.let {
            arguments += listOf("-b", "${it.directory.path}:${SystemBusBridge.guestDirectory}",
                "-b", "${it.runtime.path}:/run/dbus")
        }
        request.desktop?.takeIf { desktop -> desktop.gpuDevice?.let { File(it).canWrite() } == true }
            ?.stagePRootDriver()?.let { arguments += listOf("-b", "${it.path}:/tmp/workspace-driver!") }
        val mali = File("/dev/mali0")
        if (request.desktop?.wantsMali == true && mali.canRead() && mali.canWrite())
            arguments += listOf("-b", mali.path)
        val kgsl = File("/dev/kgsl-3d0")
        if (request.desktop?.wantsKgsl == true && kgsl.canRead() && kgsl.canWrite())
            arguments += listOf("-b", kgsl.path)
        val heap = File("/dev/dma_heap/system")
        if (request.desktop?.wantsDmaHeap == true && heap.canRead() && heap.canWrite())
            arguments += listOf("-b", heap.path)
        return ProcessBuilder(arguments + (request.systemBus?.wrap(request.command) ?: request.command)).redirectErrorStream(true).apply {
            environment().apply {
                clear()
                put("PROOT_LOADER", File(bin, "libworkspace_proot_loader.so").path)
                put("PROOT_TMP_DIR", context.cacheDir.path)
                put("PROOT_NO_SECCOMP", "1")
                put("PATH", "/usr/local/bin:/usr/bin:/bin:/usr/local/sbin:/usr/sbin:/sbin")
                put("HOME", if (request.ordinaryUser) "/home/workspace-$uid" else "/root")
                put("USER", if (request.ordinaryUser) "workspace-$uid" else "root")
                put("LOGNAME", getValue("USER"))
                put("TERM", "xterm-256color")
                put("LANG", "C.UTF-8")
                put("container", "workspace-proot")
            }
        }
    }

    private fun mountTable(rootfs: File, sharedMemory: File?): List<String> {
        val storage = checkNotNull(rootfs.parentFile)
        val mounts = listOfNotNull(
            Triple("walden-rootfs", "/", rootfs),
            sharedMemory?.let { Triple("walden-shm", "/dev/shm", it) },
        )
        val table = AtomicFile(File(storage, "proc-mounts"))
        val info = AtomicFile(File(storage, "proc-mountinfo"))
        writeMountTable(table, mounts.joinToString("\n", postfix = "\n") { (name, target, _) ->
            "$name $target proot rw,nosuid,nodev 0 0"
        })
        writeMountTable(info, mounts.mapIndexed { index, (name, target, source) ->
            val device = Os.stat(source.path).st_dev
            val major = (device shr 8 and 0xfff) or (device shr 32 and 0xfffff000)
            val minor = (device and 0xff) or (device shr 12 and 0xffffff00)
            "${index + 1} ${if (index == 0) 0 else 1} $major:$minor / $target rw,nosuid,nodev - proot $name rw"
        }.joinToString("\n", postfix = "\n"))
        return listOf("-b", "${table.baseFile.path}:/proc/mounts!",
            "-b", "${table.baseFile.path}:/proc/self/mounts!", "-b", "${info.baseFile.path}:/proc/self/mountinfo!")
    }

    private fun writeMountTable(file: AtomicFile, contents: String) {
        val output = file.startWrite()
        try {
            output.write(contents.encodeToByteArray())
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }
}

internal class SessionHandle(val process: java.lang.Process) : Closeable {
    @Synchronized
    fun send(bytes: ByteArray) {
        val stream = process.outputStream
        for (offset in bytes.indices step 8192) {
            val size = minOf(8192, bytes.size - offset)
            stream.write(byteArrayOf(0, size.toByte(), (size shr 8).toByte(), 0, 0))
            stream.write(bytes, offset, size)
        }
        stream.flush()
    }

    @Synchronized
    fun resize(rows: Int, columns: Int) {
        process.outputStream.write(byteArrayOf(1, rows.toByte(), (rows shr 8).toByte(),
            columns.toByte(), (columns shr 8).toByte()))
        process.outputStream.flush()
    }

    override fun close() {
        runCatching { process.outputStream.close() }
        process.destroy()
    }
}
