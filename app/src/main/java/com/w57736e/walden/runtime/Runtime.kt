package com.w57736e.walden.runtime

import com.w57736e.walden.R
import com.w57736e.walden.tr

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.util.AtomicFile
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.bridge.SystemBusBridge
import com.w57736e.walden.model.ChrootDevices
import com.w57736e.walden.model.DmaHeapAccess
import com.w57736e.walden.model.ExternalRootfs
import com.w57736e.walden.model.GuestRelease
import com.w57736e.walden.model.GuestAccount
import com.w57736e.walden.model.RuntimeMode
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.TimeUnit

internal data class DesktopBindings(
    val storage: File,
    val useAhb: Boolean,
    val hasDevices: Boolean,
    val wantsMali: Boolean,
    val wantsKgsl: Boolean,
    val driverStage: File?,
    val driverPackageId: String?,
) {
    val usesHardwareGpu get() = wantsMali || wantsKgsl
}

internal data class SessionRequest(
    val distribution: Distribution,
    val rootfs: File,
    val command: List<String> = listOf("/bin/sh", "-i"),
    val procSnapshot: File? = null,
    val desktop: DesktopBindings? = null,
    val admin: Boolean = false,
    val systemBus: SystemBusBridge? = null,
    val workingDirectory: String = "/",
    val account: GuestAccount? = null,
    val redirectPrivilegedPorts: Boolean = false,
    val chrootDevices: ChrootDevices = ChrootDevices(),
    val probeStorage: File? = null,
)

internal interface GuestEngine {
    val mode: RuntimeMode
    fun start(request: SessionRequest): ProcessBuilder
    fun provision(request: SessionRequest, tty: Boolean): ProcessBuilder
}

internal class ChrootEngine(private val context: Context) : GuestEngine {
    override val mode = RuntimeMode.Chroot

    fun requireSuperuser(): String {
        check(mode.available) { tr(R.string.workspace_runtime_arm64_only) }
        return listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su")
            .firstOrNull { File(it).canExecute() }
            ?: error(tr(R.string.container_chroot_requires_root))
    }

    private fun command(id: String, arguments: List<String>): String {
        val runner = File(context.applicationInfo.nativeLibraryDir, "libwalden_isolate.so")
        return "exec " + (listOf(runner.path, context.packageName, id, Process.myUid().toString()) + arguments)
            .joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }
    }

    fun catalog(linked: ExternalRootfs): ProcessBuilder = ProcessBuilder(requireSuperuser(), "-c",
        command("catalog", listOf("--rootfs", linked.path, linked.user, "--catalog")))

    fun inspect(path: String, user: String): ExternalRootfs {
        val root = path.trim().trimEnd('/')
        val name = user.trim()
        require(root.startsWith("/data/local/") && !root.any(Char::isISOControl)) { tr(R.string.text_enter_the_absolute_root_filesystem_path_under_data_local) }
        require(Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}").matches(name)) { tr(R.string.text_enter_the_guest_username_from_etc_passwd) }
        val file = File.createTempFile("rootfs-", ".log", context.cacheDir)
        try {
            val process = ProcessBuilder(requireSuperuser(), "-c", command("inspect", listOf("--inspect", "--rootfs", root, name)))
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

    override fun start(request: SessionRequest) = launch(request, tty = true)

    override fun provision(request: SessionRequest, tty: Boolean) = launch(request.copy(admin = true), tty)

    fun eraseManagedRootfs(id: String) {
        val process = ProcessBuilder(requireSuperuser(), "-c", command(id, listOf("--erase-managed-rootfs")))
            .redirectErrorStream(true).start()
        try {
            process.outputStream.close()
            check(process.waitFor(45, TimeUnit.SECONDS)) { tr(R.string.container_delete_failed) }
            check(process.exitValue() == 0) {
                process.inputStream.readNBytes(1024).decodeToString().trim()
                    .ifEmpty { tr(R.string.container_delete_failed) }
            }
        } finally {
            if (process.isAlive) process.destroyForcibly()
            process.inputStream.close()
        }
    }

    private fun launch(request: SessionRequest, tty: Boolean): ProcessBuilder {
        val linked = request.distribution.external
        val account = request.account.takeUnless { request.admin || linked != null }
        require(account == null || (account.uid == Process.myUid() && account.gid == Process.myUid())) {
            tr(R.string.guest_chroot_user_uid, account?.username ?: "")
        }
        val arguments = buildList {
            linked?.let { addAll(listOf("--rootfs", it.path, it.user)) }
            account?.let { addAll(listOf("--user", it.username)) }
            if (request.probeStorage != null) add("--probe")
            request.desktop?.let {
                add("--desktop=${it.storage.name}")
                if (it.useAhb) add("--ahb")
                if (request.chrootDevices.gpu && it.wantsMali) add("--mali")
                if (request.chrootDevices.gpu && it.wantsKgsl) add("--kgsl")
                if (it.hasDevices) add("--host-bridge")
                if (it.driverStage != null) {
                    add("--session-driver")
                    it.driverPackageId?.let { id -> add("--driver-package=$id") }
                }
            }
            val automaticHeap = request.chrootDevices.gpu && request.desktop?.usesHardwareGpu == true
            val heap = request.chrootDevices.dmaHeap
            if (heap == DmaHeapAccess.Enabled || heap == DmaHeapAccess.Auto && automaticHeap) {
                add(if (heap == DmaHeapAccess.Enabled) "--dma-heap" else "--dma-heap-auto")
                if (request.chrootDevices.uncachedDmaHeap) add("--dma-heap-uncached")
            }
            request.systemBus?.let { add("--system-state=${it.directory.name}") }
            if (request.admin) add("--admin")
            if (!tty) add("--input-pipe")
            val guest = request.systemBus?.wrap(request.command) ?: request.command
            addAll(listOf("/bin/sh", "-c", selectDirectory, "walden-cwd", request.workingDirectory))
            addAll(guest)
        }
        val pty = File(context.applicationInfo.nativeLibraryDir, "libwalden_pty.so")
        val su = listOf(requireSuperuser(), "-c", command(request.distribution.storageId, arguments))
        return ProcessBuilder(if (tty) listOf(pty.path, "--framed") + su else su).redirectErrorStream(true)
    }

    private companion object {
        const val selectDirectory = "cd \"${'$'}1\" || exit 1; shift; exec \"${'$'}@\""
    }
}

internal class RootlessEngine(
    private val context: Context,
    override val mode: RuntimeMode = RuntimeMode.PRoot,
    private val binaries: PRootBinaries = PRootBinaries(context),
    private val qemu: QemuBinaries = QemuBinaries(context),
) : GuestEngine {
    init { require(mode.rootless) }
    override fun start(request: SessionRequest): ProcessBuilder = build(request, interactive = true)

    override fun provision(request: SessionRequest, tty: Boolean): ProcessBuilder = build(request.copy(admin = true), interactive = tty)

    private fun build(request: SessionRequest, interactive: Boolean): ProcessBuilder {
        check(mode.available) { tr(R.string.workspace_runtime_arm64_only) }
        require(!request.distribution.chrootOnly) { tr(R.string.text_this_root_filesystem_supports_chroot_only) }
        val bin = File(context.applicationInfo.nativeLibraryDir)
        val account = request.account.takeUnless { request.admin }
        val uid = account?.uid ?: 0
        val gid = account?.gid ?: 0
        val upstream = mode == RuntimeMode.PRoot
        val architecture = request.distribution.architecture
        val executable = if (upstream) binaries.executable(builtin = architecture?.emulator != null) else null
        val emulatorSource = architecture?.takeIf { it.emulator != null }?.let {
            require(upstream) { tr(R.string.qemu_builtin_required) }
            requireNotNull(qemu.executable(it)) { tr(R.string.qemu_missing, it.nameOnLinux) }
        }
        val kernelRelease = if (emulatorSource == null) "6.17.0" else
            "\\Linux\\walden\\6.17.0\\#1\\${checkNotNull(architecture).nameOnLinux}\\localdomain\\-1\\"
        check(Files.isDirectory(request.rootfs.toPath(), NOFOLLOW_LINKS))
        val rootfs = request.rootfs.canonicalFile
        val probeStorage = request.probeStorage
        val storage = probeStorage ?: checkNotNull(rootfs.parentFile)
        val links = File(probeStorage ?: rootfs, if (request.distribution.legacyLinks) ".l2s" else ".walden-l2s")
        if (upstream) check(links.mkdir() || Files.isDirectory(links.toPath(), NOFOLLOW_LINKS))
        val arguments = buildList {
            if (interactive) addAll(listOf(File(bin, "libwalden_pty.so").path, "--framed"))
            if (upstream) {
                addAll(checkNotNull(executable).command)
                addAll(listOf("--kill-on-exit", "--link2symlink", "--sysvipc", "-H", "-L",
                    "--kernel-release=$kernelRelease", "--change-id=$uid:$gid", "--rootfs=${rootfs.path}",
                    "--cwd=${request.workingDirectory}"))
                if (request.redirectPrivilegedPorts) add("-p")
            } else {
                add(File(bin, "libwalden_rootless.so").path)
                addAll(listOf("--root", rootfs.path, "--cwd", request.workingDirectory,
                    "--loader", File(bin, "libwalden_elf.so").path, "--temp", context.cacheDir.path,
                    "--uid", uid.toString(), "--gid", gid.toString()))
            }
        }.toMutableList()
        fun mount(target: String, source: File) {
            if (upstream) arguments += "--bind=${source.path}:$target!"
            else arguments += listOf("--mount", target, source.path)
        }
        if (upstream) {
            if (probeStorage == null) prepareRuntimeDirectories(rootfs, emulatorSource != null)
            else {
                prepareRuntimeDirectories(probeStorage, emulatorSource != null)
                mount("/dev", File(probeStorage, "dev"))
                if (emulatorSource != null) mount("/run/walden", File(probeStorage, "run/walden"))
            }
            mount("/proc", File("/proc"))
            mount("/dev/fd", File("/proc/self/fd"))
            mount("/proc/cpuinfo", File("/proc/cpuinfo"))
            for (path in listOf("/sys/devices/system/cpu", "/sys/devices/system/node")) {
                val source = File(path)
                if (source.canRead()) mount(path, source)
            }
            for ((target, file) in procFallbacks(storage)) mount(target, file)
        }
        for (node in listOf("null", "zero", "full", "random", "urandom", "tty", "ptmx", "pts")) {
            val device = File("/dev", node)
            if (runCatching { Os.lstat(device.path) }.isSuccess) mount(device.path, device)
        }
        val shm = File(storage, "shm")
        val sharedMemory = shm.takeIf { it.mkdir() || Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) }
        if (sharedMemory != null) Os.chmod(sharedMemory.path, 0x3ff)
        sharedMemory?.let { mount("/dev/shm", it) }
        for ((target, file) in mountTable(rootfs, storage, sharedMemory)) mount(target, file)
        request.procSnapshot?.listFiles()?.filter(File::isFile)?.forEach { file ->
            mount("/proc/${file.name}", file)
        }
        request.desktop?.let {
            mount("/run/user/$uid", it.storage)
            mount("/tmp/.X11-unix", File(it.storage, ".X11-unix"))
            if (it.hasDevices) mount("/tmp/workspace-host", File(it.storage, "workspace-host"))
        }
        request.systemBus?.let {
            mount(SystemBusBridge.guestDirectory, it.directory)
            mount("/run/dbus", it.runtime)
        }
        request.desktop?.driverStage?.let { mount("/tmp/workspace-driver", it) }
        fun mountDevice(path: String, enabled: Boolean) {
            val device = File(path)
            if (enabled && device.canRead() && device.canWrite()) mount(path, device)
        }
        mountDevice("/dev/mali0", request.desktop?.wantsMali == true)
        mountDevice("/dev/kgsl-3d0", request.desktop?.wantsKgsl == true)
        if (!upstream) arguments += "--"
        val guest = request.systemBus?.wrap(request.command) ?: request.command
        val emulator = emulatorSource?.let { qemu.forSession(it, probeStorage ?: context.cacheDir) }
        if (emulator != null) arguments += "--qemu=${emulator.path}"
        val guestCommand = if (upstream) {
            val wrapper = "/run/walden/proot-exec"
            mount(wrapper, File(bin, "libwalden_proot_probe.so"))
            listOf(wrapper) + guest
        } else guest
        return ProcessBuilder(arguments + guestCommand).redirectErrorStream(true).apply {
            environment().apply {
                clear()
                put("PATH", "/usr/local/bin:/usr/bin:/bin:/usr/local/sbin:/usr/sbin:/sbin")
                put("HOME", account?.home ?: "/root")
                put("USER", account?.username ?: "root")
                put("LOGNAME", getValue("USER"))
                put("TERM", "xterm-256color")
                put("LANG", "C.UTF-8")
                put("container", if (upstream) "proot-distro" else "walden-rootless")
                if (upstream) {
                    put("PD_CONTAINER", request.distribution.id)
                    put("PROOT_LOADER", File(bin, "libwalden_proot_loader.so").path)
                    put("PROOT_TMP_DIR", context.cacheDir.path)
                    put("WALDEN_SCOPED_PROC", "1")
                    put("PROOT_L2S_DIR", links.path)
                    if (emulator != null) {
                        put("PROOT_WALDEN_ISOLATED_QEMU", "1")
                        put("PROOT_WALDEN_QEMU_COPY", "1")
                    }
                    executable?.libraries?.let { put("LD_LIBRARY_PATH", it) }
                    executable?.preload?.let { put("LD_PRELOAD", it) }
                }
            }
        }
    }

    private fun prepareRuntimeDirectories(rootfs: File, emulated: Boolean) {
        // The loader opens the same QEMU binding again on every guest exec.
        val paths = if (emulated) listOf("dev", "run", "run/walden") else listOf("dev")
        for (name in paths) {
            val directory = File(rootfs, name).toPath()
            if (!Files.exists(directory, NOFOLLOW_LINKS)) try {
                Files.createDirectory(directory)
            } catch (_: java.nio.file.FileAlreadyExistsException) {
                // Another launch initialized this rootfs.
            }
            check(Files.isDirectory(directory, NOFOLLOW_LINKS))
        }
        val devices = File(rootfs, "dev").toPath()
        for ((descriptor, name) in listOf("stdin", "stdout", "stderr").withIndex()) {
            val path = devices.resolve(name)
            if (!Files.exists(path, NOFOLLOW_LINKS)) try {
                Files.createSymbolicLink(path, Path.of("/proc/self/fd/$descriptor"))
            } catch (_: java.nio.file.FileAlreadyExistsException) {
                // Another launch initialized this rootfs.
            }
        }
    }

    private data class GuestMount(val source: String, val target: String, val type: String, val backing: File)

    private fun mountTable(rootfs: File, storage: File, sharedMemory: File?): List<Pair<String, File>> {
        val mounts = listOfNotNull(
            GuestMount("walden-rootfs", "/", "walden-rootless", rootfs),
            GuestMount("proc", "/proc", "proc", File("/proc")),
            sharedMemory?.let { GuestMount("walden-shm", "/dev/shm", "walden-rootless", it) },
            File("/dev/pts").takeIf(File::exists)?.let { GuestMount("devpts", "/dev/pts", "devpts", it) },
        )
        val table = AtomicFile(File(storage, "proc-mounts"))
        val info = AtomicFile(File(storage, "proc-mountinfo"))
        val stats = AtomicFile(File(storage, "proc-mountstats"))
        writeMountTable(table, mounts.joinToString("\n", postfix = "\n") { (name, target, type, _) ->
            "$name $target $type rw,nosuid,nodev 0 0"
        })
        writeMountTable(info, mounts.mapIndexed { index, (name, target, type, source) ->
            val device = Os.stat(source.path).st_dev
            val major = (device shr 8 and 0xfff) or (device shr 32 and 0xfffff000)
            val minor = (device and 0xff) or (device shr 12 and 0xffffff00)
            "${index + 1} ${if (index == 0) 0 else 1} $major:$minor / $target rw,nosuid,nodev - $type $name rw"
        }.joinToString("\n", postfix = "\n"))
        writeMountTable(stats, mounts.joinToString("\n", postfix = "\n") { (name, target, type, _) ->
            "device $name mounted on $target with fstype $type"
        })
        return listOf("/proc/mounts" to table.baseFile, "/proc/self/mounts" to table.baseFile,
            "/proc/self/mountinfo" to info.baseFile, "/proc/mountinfo" to info.baseFile,
            "/proc/mountstats" to stats.baseFile, "/proc/self/mountstats" to stats.baseFile)
    }

    private fun procFallbacks(storage: File): List<Pair<String, File>> {
        val boot = (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 1000
        val cpuTimes = "0 0 0 0 0 0 0 0 0 0"
        val processors = Runtime.getRuntime().availableProcessors()
        val defaults = mapOf(
            "stat" to buildString {
                appendLine("cpu  $cpuTimes")
                repeat(processors) { appendLine("cpu$it $cpuTimes") }
                appendLine("btime $boot")
                appendLine("ctxt 0\nprocesses 0\nprocs_running 0\nprocs_blocked 0")
            },
            "uptime" to "${SystemClock.elapsedRealtime() / 1000}.00 0.00\n",
            "loadavg" to "0.00 0.00 0.00 0/0 0\n",
            "version" to "Linux version ${Os.uname().release}\n",
            "vmstat" to "pgpgin 0\npgpgout 0\npswpin 0\npswpout 0\npgfault 0\npgmajfault 0\n",
            "sys/kernel/cap_last_cap" to "40\n",
            "sys/kernel/overflowuid" to "65534\n",
            "sys/kernel/overflowgid" to "65534\n",
            "sys/fs/inotify/max_user_watches" to "4096\n",
        )
        return defaults.mapNotNull { (name, value) ->
            val guest = "/proc/$name"
            if (runCatching { File(guest).inputStream().use { it.read() } }.isSuccess) return@mapNotNull null
            val file = AtomicFile(File(storage, "proc-${name.replace('/', '_')}"))
            writeMountTable(file, value)
            guest to file.baseFile
        }
    }

    private fun writeMountTable(file: AtomicFile, contents: String) {
        synchronized(snapshotWrites) {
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

    private companion object {
        val snapshotWrites = Any()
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
