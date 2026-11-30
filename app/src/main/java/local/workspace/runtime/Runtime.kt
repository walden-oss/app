package local.workspace.runtime

import android.content.Context
import android.os.Process
import local.workspace.model.Distribution
import local.workspace.model.RuntimeMode
import java.io.Closeable
import java.io.File

internal data class SessionRequest(
    val distribution: Distribution,
    val rootfs: File,
    val command: List<String> = listOf("/bin/sh", "-i"),
    val cpuSnapshot: File? = null,
    val desktop: DesktopSession? = null,
)

internal interface GuestEngine {
    val mode: RuntimeMode
    fun start(request: SessionRequest): ProcessBuilder
}

internal class ChrootEngine(private val context: Context) : GuestEngine {
    override val mode = RuntimeMode.Chroot
    override fun start(request: SessionRequest): ProcessBuilder {
        val runner = File(context.applicationInfo.nativeLibraryDir, "libworkspace_isolate.so")
        val arguments = buildList {
            addAll(listOf(runner.path, context.packageName, request.distribution.id, Process.myUid().toString()))
            request.desktop?.let {
                add("--desktop=${it.storage.name}")
                if (it.wantsMali) add("--mali")
                if (it.wantsDmaHeap) add("--dma-heap")
            }
            addAll(request.command)
        }
        val pty = File(context.applicationInfo.nativeLibraryDir, "libworkspace_pty.so")
        return ProcessBuilder(pty.path, "/system/bin/su", "-c", "exec " + arguments.joinToString(" ") {
            "'" + it.replace("'", "'\\''") + "'"
        }).redirectErrorStream(true)
    }
}

internal class PRootEngine(private val context: Context) : GuestEngine {
    override val mode = RuntimeMode.PRoot
    override fun start(request: SessionRequest): ProcessBuilder {
        val bin = File(context.applicationInfo.nativeLibraryDir)
        val arguments = mutableListOf(File(bin, "libworkspace_pty.so").path, File(bin, "libworkspace_proot.so").path,
            "-0", "-r", request.rootfs.path, "-w", "/")
        for (node in listOf("null", "zero", "random", "urandom", "tty")) {
            arguments += listOf("-b", "/dev/$node")
        }
        request.cpuSnapshot?.let { arguments += listOf("-b", "${it.path}:/proc/stat") }
        request.desktop?.let { arguments += listOf("-b", "${it.storage.path}:/tmp") }
        val mali = File("/dev/mali0")
        if (request.desktop?.wantsMali == true && mali.canRead() && mali.canWrite())
            arguments += listOf("-b", mali.path)
        val heap = File("/dev/dma_heap/system")
        if (request.desktop?.wantsDmaHeap == true && heap.canRead() && heap.canWrite())
            arguments += listOf("-b", heap.path)
        return ProcessBuilder(arguments + request.command).redirectErrorStream(true).apply {
            environment().apply {
                clear()
                put("PROOT_LOADER", File(bin, "libworkspace_proot_loader.so").path)
                put("PROOT_TMP_DIR", context.cacheDir.path)
                put("PROOT_NO_SECCOMP", "1")
                put("PATH", "/usr/local/bin:/usr/bin:/bin")
                put("HOME", "/root")
                put("TERM", "dumb")
                put("LANG", "C.UTF-8")
                put("container", "workspace-proot")
            }
        }
    }
}

internal class SessionHandle(val process: java.lang.Process) : Closeable {
    private val writer = process.outputStream.bufferedWriter()
    @Synchronized
    fun send(command: String) {
        require(!command.contains('\u0000'))
        writer.appendLine(command)
        writer.flush()
    }

    override fun close() {
        runCatching { process.outputStream.close() }
        process.destroy()
    }
}
