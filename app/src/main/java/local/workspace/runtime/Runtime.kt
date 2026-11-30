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

internal class RootlessEngine(private val context: Context) : GuestEngine {
    override val mode = RuntimeMode.PRoot
    override fun start(request: SessionRequest): ProcessBuilder = build(request, interactive = true)

    fun provision(request: SessionRequest, tty: Boolean = false): ProcessBuilder = build(request, interactive = tty)

    private fun build(request: SessionRequest, interactive: Boolean): ProcessBuilder {
        require(!request.distribution.chrootOnly) { tr(R.string.text_this_root_filesystem_supports_chroot_only) }
        val bin = File(context.applicationInfo.nativeLibraryDir)
        val uid = Process.myUid()
        val identity = if (request.ordinaryUser) uid else 0
        val arguments = buildList {
            if (interactive) addAll(listOf(File(bin, "libworkspace_pty.so").path, "--framed"))
            add(File(bin, "libwalden_rootless.so").path)
            addAll(listOf("--root", request.rootfs.path, "--cwd", request.workingDirectory,
                "--loader", File(bin, "libwalden_elf.so").path, "--temp", context.cacheDir.path,
                "--uid", identity.toString(), "--gid", identity.toString()))
        }.toMutableList()
        fun mount(target: String, source: File) {
            arguments += listOf("--mount", target, source.path)
        }
        for (node in listOf("null", "zero", "full", "random", "urandom", "tty", "ptmx", "pts")) {
            val device = File("/dev", node)
            if (runCatching { Os.lstat(device.path) }.isSuccess) mount(device.path, device)
        }
        val shm = File(request.rootfs.parentFile, "shm")
        val sharedMemory = shm.takeIf { it.isDirectory || it.mkdir() }
        sharedMemory?.let { mount("/dev/shm", it) }
        arguments += mountTable(request.rootfs, sharedMemory)
        request.procSnapshot?.listFiles()?.filter(File::isFile)?.forEach { file ->
            mount("/proc/${file.name}", file)
        }
        request.desktop?.let {
            mount("/run/user/0", it.storage)
            mount("/tmp/.X11-unix", File(it.storage, ".X11-unix"))
            if (it.hasDevices) mount("/tmp/workspace-host", File(it.storage, "workspace-host"))
        }
        request.systemBus?.let {
            mount(SystemBusBridge.guestDirectory, it.directory)
            mount("/run/dbus", it.runtime)
        }
        request.desktop?.takeIf { desktop -> desktop.gpuDevice?.let { File(it).canWrite() } == true }
            ?.stagePRootDriver()?.let { mount("/tmp/workspace-driver", it) }
        fun mountDevice(path: String, enabled: Boolean) {
            val device = File(path)
            if (enabled && device.canRead() && device.canWrite()) mount(path, device)
        }
        mountDevice("/dev/mali0", request.desktop?.wantsMali == true)
        mountDevice("/dev/kgsl-3d0", request.desktop?.wantsKgsl == true)
        mountDevice("/dev/dma_heap/system", request.desktop?.wantsDmaHeap == true)
        arguments += "--"
        return ProcessBuilder(arguments + (request.systemBus?.wrap(request.command) ?: request.command)).redirectErrorStream(true).apply {
            environment().apply {
                clear()
                put("PATH", "/usr/local/bin:/usr/bin:/bin:/usr/local/sbin:/usr/sbin:/sbin")
                put("HOME", if (request.ordinaryUser) "/home/workspace-$uid" else "/root")
                put("USER", if (request.ordinaryUser) "workspace-$uid" else "root")
                put("LOGNAME", getValue("USER"))
                put("TERM", "xterm-256color")
                put("LANG", "C.UTF-8")
                put("container", "walden-rootless")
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
            "$name $target walden-rootless rw,nosuid,nodev 0 0"
        })
        writeMountTable(info, mounts.mapIndexed { index, (name, target, source) ->
            val device = Os.stat(source.path).st_dev
            val major = (device shr 8 and 0xfff) or (device shr 32 and 0xfffff000)
            val minor = (device and 0xff) or (device shr 12 and 0xffffff00)
            "${index + 1} ${if (index == 0) 0 else 1} $major:$minor / $target rw,nosuid,nodev - walden-rootless $name rw"
        }.joinToString("\n", postfix = "\n"))
        return listOf("--mount", "/proc/mounts", table.baseFile.path,
            "--mount", "/proc/mountinfo", info.baseFile.path)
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
