package com.w57736e.walden.runtime

import android.util.AtomicFile
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.w57736e.walden.R
import com.w57736e.walden.tr
import com.w57736e.walden.bridge.SystemBusBridge
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.model.GuestAccount
import com.w57736e.walden.model.RuntimeMode
import com.w57736e.walden.model.Settings
import com.w57736e.walden.preset.GuestCommand
import com.w57736e.walden.terminal.TerminalBuffer

internal data class GuestLaunch(
    val distribution: Distribution,
    val settings: Settings,
    val requested: RuntimeMode,
    val desktop: DesktopSession?,
    val admin: Boolean,
    val terminalCommand: GuestCommand?,
    val command: List<String>,
)

internal class GuestSessionRunner(
    scope: CoroutineScope,
    private val cache: File,
    private val engines: Map<RuntimeMode, GuestEngine>,
    private val rootfs: (Distribution) -> File,
    private val sessionAccount: (Distribution, String) -> GuestAccount?,
    private val createSystemBus: (Distribution) -> SystemBusBridge,
    private val readProc: () -> Map<String, String>,
    private val launcherCheck: (Distribution, RuntimeMode) -> ReadinessCheck,
    private val cpuCheck: (RuntimeMode, Boolean, Map<String, String>) -> ReadinessCheck?,
    private val transcript: SessionTranscript,
) {
    @Volatile var rootConfirmed = false
    @Volatile private var handle: SessionHandle? = null
    private val terminalInput = Channel<Pair<SessionHandle, (SessionHandle) -> Unit>>(256)

    init {
        scope.launch(Dispatchers.IO) {
            for ((target, action) in terminalInput) if (handle === target) runCatching { action(target) }
        }
    }

    fun terminal() = TerminalBuffer(onResize = { rows, columns ->
        handle?.let { terminalInput.trySend(it to { session -> session.resize(rows, columns) }) }
    }) { bytes ->
        handle?.let { terminalInput.trySend(it to { session -> session.send(bytes) }) }
    }

    fun stop() { handle?.close() }
    fun close() { terminalInput.close() }

    suspend fun run(plan: GuestLaunch, terminal: TerminalBuffer?, isRunning: () -> Boolean,
                    diagnostic: (ReadinessCheck) -> Unit): Int? = coroutineScope {
        val (distribution, settings, requested, desktop, admin, terminalCommand, command) = plan
        val devices = settings.devices
        val syncStats = devices.syncStats
        fun launchIssue(key: String, label: String, error: String) =
            diagnostic(ReadinessCheck(key, label, false, error))
        var exitCode: Int? = null
        var systemBus: SystemBusBridge? = null
        try {
            val account = if (admin || (desktop != null && desktop.action == null)) null
                else sessionAccount(distribution, settings.guestUsername)
            val startsRootless = requested.rootless ||
                (requested == RuntimeMode.Auto && !rootConfirmed)
            val wantsBus = devices.status && (!admin || startsRootless)
            if (wantsBus) systemBus = runCatching { createSystemBus(distribution) }
                .onFailure { diagnostic(systemBusCheck(null,
                    failure = it.localizedMessage ?: tr(R.string.workspace_check_bus_bridge_failed))) }.getOrNull()
            else diagnostic(systemBusCheck(null, enabled = false))
            val workingDirectory = terminalCommand?.workingDirectory ?: when {
                account != null && desktop == null -> account.home
                admin -> "/root"
                else -> distribution.external?.home ?: "/"
            }
            val request = SessionRequest(distribution, rootfs(distribution), command,
                admin = admin, systemBus = systemBus, workingDirectory = workingDirectory, account = account,
                redirectPrivilegedPorts = settings.redirectPrivilegedPorts, chrootDevices = settings.chrootDevices)
            val modes = when (requested) {
                RuntimeMode.Auto -> if (rootConfirmed) listOf(RuntimeMode.Chroot, RuntimeMode.PRoot) else listOf(RuntimeMode.PRoot)
                else -> listOf(requested)
            }
            for (mode in modes) {
                if (!isRunning()) break
                systemBus?.rootAvailable = false
                diagnostic(launcherCheck(distribution, mode))
                desktop?.deviceFailure?.let {
                    launchIssue("desktop-device", tr(R.string.workspace_check_desktop_devices), it)
                }
                val sample = if (mode.rootless && syncStats)
                    runCatching(readProc).getOrDefault(emptyMap()) else emptyMap()
                var procError: String? = null
                val proc = if (sample.isEmpty()) null else runCatching {
                    val directory = Files.createTempDirectory(cache.toPath(), "ws-proc-").toFile()
                    try {
                        for ((name, text) in sample) File(directory, name).writeText(text)
                        directory
                    } catch (error: Exception) {
                        directory.deleteRecursively()
                        throw error
                    }
                }.onFailure { procError = it.localizedMessage ?: it.javaClass.simpleName }.getOrNull()
                cpuCheck(mode, syncStats, if (proc == null) emptyMap() else sample)?.let {
                    diagnostic(if (procError == null) it else it.copy(
                        detail = tr(R.string.workspace_check_cpu_stage_failed), evidence = procError))
                }
                var updater: Job? = null
                val process = try {
                    val needsSoftware = mode.rootless && desktop != null &&
                        (desktop.useAhb || !desktop.gpuAccessible())
                    if (needsSoftware) {
                        launchIssue("graphics", "Mesa", tr(R.string.text_proot_is_using_mesa_software_rendering))
                    } else desktop?.driver?.let {
                        diagnostic(ReadinessCheck("graphics", "Mesa", true, it.label, badge = it.target))
                    }
                    val args = desktop?.let {
                        it.command(mode, needsSoftware, account?.uid ?: 0, it.configureRuntime(mode))
                    } ?: command
                    val bindings = desktop?.launchBindings(mode, needsSoftware)
                    engines.getValue(mode).start(request.copy(procSnapshot = proc, command = args, desktop = bindings)).start()
                } catch (error: Exception) {
                    if (mode == RuntimeMode.Chroot) rootConfirmed = false
                    proc?.deleteRecursively()
                    launchIssue("attempt-${mode.name}", mode.label, error.localizedMessage ?: tr(R.string.text_launch_failed))
                    continue
                }
                var initialized = mode.rootless
                SessionHandle(process).use { current ->
                    handle = current
                    terminal?.sendSize()
                    val deadline = if (mode == RuntimeMode.Chroot) launch {
                        delay(if (requested == RuntimeMode.Auto) 12000 else 30000)
                        launchIssue("attempt-${mode.name}", mode.label, tr(R.string.workspace_chroot_timeout))
                        current.close()
                    } else null
                    try {
                        if (!isRunning()) current.close()
                        if (proc != null) updater = launch(Dispatchers.IO) {
                            var previous = sample
                            while (true) {
                                delay(750)
                                val current = runCatching(readProc).getOrDefault(emptyMap())
                                    .filterKeys { it in sample }
                                for ((name, text) in current) {
                                    if (text != previous[name]) runCatching {
                                        val file = AtomicFile(File(proc, name))
                                        val output = file.startWrite()
                                        try {
                                            output.write(text.toByteArray())
                                            file.finishWrite(output)
                                        } catch (error: Exception) {
                                            file.failWrite(output)
                                            throw error
                                        }
                                    }
                                }
                                previous = previous + current
                            }
                        }
                        val output = GuestOutput(process.inputStream) { event ->
                            val notice = event.notice
                            when {
                                mode == RuntimeMode.Chroot && notice == GuestNotice.CHROOT_READY -> {
                                    deadline?.cancel()
                                    initialized = true
                                    rootConfirmed = true
                                    systemBus?.rootAvailable = true
                                }
                                mode == RuntimeMode.Chroot && notice == GuestNotice.CHROOT_PROC_FALLBACK ->
                                    launchIssue("proc-fallback", tr(R.string.workspace_check_processes),
                                        tr(R.string.workspace_check_proc_fallback))
                                systemBus != null && notice.isBusStatus -> diagnostic(systemBusCheck(event))
                            }
                        }
                        if (terminal == null) {
                            output.bufferedReader().useLines { lines -> lines.forEach(transcript::appendLine) }
                        } else {
                            val bytes = object : java.io.FilterInputStream(output) {
                                override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
                                    val count = super.read(buffer, offset, size)
                                    if (count > 0) terminal.feed(buffer, count, offset)
                                    return count
                                }
                            }
                            bytes.reader().use { reader ->
                                val chunk = CharArray(4096)
                                while (true) {
                                    val count = reader.read(chunk)
                                    if (count < 0) break
                                    transcript.append(chunk, count)
                                }
                            }
                        }
                    } finally {
                        deadline?.cancel()
                        handle = null
                        updater?.cancel()
                        updater?.join()
                        proc?.deleteRecursively()
                    }
                }
                if (mode == RuntimeMode.Chroot && !initialized) rootConfirmed = false
                if (!process.isAlive || process.waitFor(2, TimeUnit.SECONDS)) {
                    val code = process.waitFor()
                    exitCode = code
                    val detail = tr(R.string.text_1_exited_with_status_2, mode.label, code)
                    if (!initialized && isRunning())
                        launchIssue("attempt-${mode.name}", mode.label, detail)
                    else diagnostic(ReadinessCheck("result", tr(R.string.workspace_check_session_result),
                        if (isRunning()) code == 0 else null, detail))
                    if (initialized || code == 0 || !isRunning()) break
                } else break
            }
        } catch (error: Exception) {
            if (isRunning()) launchIssue("result", tr(R.string.workspace_check_session_result),
                error.localizedMessage ?: tr(R.string.text_launch_failed))
        } finally {
            systemBus?.close()
        }
        exitCode
    }
}
