package local.workspace

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import local.workspace.bridge.ShizukuAccess
import local.workspace.bridge.procNames
import local.workspace.driver.MesaDepot
import local.workspace.driver.MesaGpu
import local.workspace.driver.MesaInstall
import local.workspace.driver.MesaRelease
import local.workspace.model.Distribution
import local.workspace.model.ProbePreset
import local.workspace.model.RuntimeMode
import local.workspace.model.Settings
import local.workspace.runtime.ChrootEngine
import local.workspace.runtime.DesktopSession
import local.workspace.runtime.PRootEngine
import local.workspace.runtime.SessionHandle
import local.workspace.runtime.SessionRequest
import local.workspace.store.WorkspaceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.Closeable
import java.io.File

internal data class WorkspaceState(
    val settings: Settings = Settings(),
    val distributions: List<Distribution> = emptyList(),
    val selected: Distribution? = null,
    val running: Boolean = false,
    val importing: Boolean = false,
    val status: String? = null,
    val shizuku: String = "尚未连接",
    val logs: String = "",
    val drivers: DriverState = DriverState(),
)

internal data class DriverState(
    val installed: List<MesaInstall> = emptyList(),
    val releases: List<MesaRelease> = emptyList(),
    val progress: String? = null,
    val error: String? = null,
    val nextPage: Int? = null,
)

internal class WorkspaceController(private val context: Context) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = WorkspaceStore(context.filesDir)
    private val depot = MesaDepot(context.filesDir)
    private val chroot = ChrootEngine(context)
    private val engines = listOf(chroot, PRootEngine(context)).associateBy { it.mode }
    val state = MutableStateFlow(WorkspaceState())
    private val access = ShizukuAccess(context) { value -> state.update { it.copy(shizuku = value) } }
    @Volatile private var handle: SessionHandle? = null
    @Volatile var mediaForeground = false
    private var session: Job? = null
    private var detection: Job? = null

    init {
        runCatching {
            val distributions = store.distributions()
            val selected = store.selected(distributions)
            state.value = WorkspaceState(store.settings(selected), distributions, selected, shizuku = state.value.shizuku, logs = store.lastLog(),
                drivers = DriverState(installed = depot.installed()))
            if (selected?.release == null) detectRootfs()
        }.onFailure { message(it.localizedMessage) }
    }

    fun select(distribution: Distribution) {
        runCatching { store.settings(distribution).also { store.select(distribution) } }
            .onSuccess { settings -> state.update { it.copy(selected = distribution, settings = settings) } }
            .onFailure { message(it.localizedMessage) }
        if (distribution.release == null) detectRootfs()
    }
    fun shizuku() = access.connect()

    fun detectRootfs() {
        val distribution = state.value.selected ?: return
        val external = distribution.external ?: return
        detection?.cancel()
        detection = scope.launch {
            val updated = runCatching {
                runInterruptible(Dispatchers.IO) {
                    val inspected = chroot.inspect(external.path, external.user)
                    if (inspected == external) distribution else store.attach(distribution.name, inspected)
                }
            }.getOrNull() ?: return@launch
            state.update { current ->
                current.copy(distributions = current.distributions.map { if (it.id == updated.id) updated else it },
                    selected = if (current.selected?.id == updated.id) updated else current.selected)
            }
        }
    }

    fun refreshDrivers() = loadDrivers(1)

    fun olderDrivers() {
        state.value.drivers.nextPage?.let(::loadDrivers)
    }

    private fun loadDrivers(page: Int) = driverWork(if (page == 1) "检查 LFDev 发布" else "读取历代 LFDev 发布") {
        val batch = runInterruptible(Dispatchers.IO) { depot.releases(page) }
        state.update {
            val releases = if (page == 1) batch.releases else (it.drivers.releases + batch.releases).distinctBy { row -> row.digest }
            it.copy(drivers = it.drivers.copy(releases = releases, nextPage = if (batch.more) page + 1 else null))
        }
    }

    fun downloadDriver(release: MesaRelease) = driverWork("下载 ${release.tag}") {
        var reported = -1L
        val result = runInterruptible(Dispatchers.IO) {
            depot.download(release) { bytes ->
                val percent = bytes * 100 / release.bytes
                if (percent != reported) {
                    reported = percent
                    state.update { it.copy(drivers = it.drivers.copy(progress = "下载 ${release.tag} · $percent%")) }
                }
            }
        }
        savedDriver(result)
    }

    fun importDriver(uri: Uri, target: String, gpu: MesaGpu) = driverWork("校验本地驱动") {
        val result = runInterruptible(Dispatchers.IO) {
            requireNotNull(context.contentResolver.openInputStream(uri)).use { depot.import(it, target, gpu) }
        }
        savedDriver(result)
    }

    private fun savedDriver(install: MesaInstall) {
        state.update { it.copy(drivers = it.drivers.copy(installed = depot.installed())) }
        message("${install.label} 已缓存，可在驱动列表中选择")
    }

    private fun driverWork(label: String, work: suspend () -> Unit) {
        if (state.value.drivers.progress != null) return
        state.update { it.copy(drivers = it.drivers.copy(progress = label, error = null)) }
        scope.launch {
            try {
                work()
            } catch (error: Exception) {
                state.update { it.copy(drivers = it.drivers.copy(error = error.localizedMessage ?: "驱动操作失败")) }
            } finally {
                state.update { it.copy(drivers = it.drivers.copy(progress = null)) }
            }
        }
    }

    fun save(settings: Settings, announce: Boolean = true) {
        runCatching { store.save(settings, state.value.selected) }
            .onSuccess { state.update { it.copy(settings = settings, status = if (announce) "配置已保存" else null) } }
            .onFailure { message(it.localizedMessage) }
    }

    fun importRootfs(uri: Uri, name: String) {
        if (state.value.importing) return
        state.update { it.copy(importing = true) }
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { store.import(name, it) }
                        .also(store::select)
                }
                val settings = store.settings(result)
                state.update { it.copy(distributions = store.distributions(), selected = result, settings = settings, status = "根文件系统已导入") }
            } catch (error: Exception) {
                message(error.localizedMessage)
            } finally {
                state.update { it.copy(importing = false) }
            }
        }
    }

    fun attachRootfs(name: String, path: String, user: String) {
        if (state.value.importing) return
        state.update { it.copy(importing = true, status = "正在读取现有 rootfs") }
        scope.launch {
            try {
                val entry = withContext(Dispatchers.IO) { store.attach(name, chroot.inspect(path, user)).also(store::select) }
                val settings = store.settings(entry)
                state.update { it.copy(distributions = store.distributions(), selected = entry, settings = settings,
                    status = "根文件系统已连接 · 仅 Chroot") }
            } catch (error: Exception) {
                message(error.localizedMessage)
            } finally {
                state.update { it.copy(importing = false) }
            }
        }
    }

    fun profiles(uri: Uri) {
        scope.launch {
            try {
                val json = withContext(Dispatchers.IO) {
                    val data = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readNBytes(524289) }
                    require(data.size <= 524288) { "配置文件过大" }
                    JSONObject(data.toString(Charsets.UTF_8))
                }
                if (json.has("profiles")) {
                    val rows = json.getJSONArray("profiles")
                    require(rows.length() in 1..500) { "配置文件须包含 1 至 500 份 Probe 配置" }
                    save(state.value.settings.copy(retainedProbeProfiles = List(rows.length()) { rows.getJSONObject(it).toString() }))
                } else {
                    save(Settings.decode(json))
                }
            } catch (error: Exception) { message(error.localizedMessage) }
        }
    }

    fun applyPreset(index: Int) {
        val current = state.value.settings
        runCatching { ProbePreset(current.retainedProbeProfiles[index]).applyTo(current) }
            .onSuccess { save(it) }.onFailure { message(it.localizedMessage) }
    }

    fun export(uri: Uri) {
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter().use {
                        it.write(state.value.settings.encode().toString(2))
                    }
                }
            }.onSuccess { message("配置已导出") }.onFailure { message(it.localizedMessage) }
        }
    }

    fun exportLog(uri: Uri) {
        val content = state.value.logs
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(content) }
                }
            }.onSuccess { message("会话日志已导出") }.onFailure { message(it.localizedMessage) }
        }
    }

    fun prepareDesktop(presetIndex: Int? = null): DesktopSession? {
        val distribution = state.value.selected ?: return null
        if (session?.isActive == true) return null
        val settings = state.value.settings
        return runCatching {
            val preset = presetIndex?.let { ProbePreset(settings.retainedProbeProfiles[it]) }
            val driver = settings.mesaPackage.takeIf { preset == null && it.isNotEmpty() }?.let {
                requireNotNull(depot.find(it)) { "缓存中的 Mesa 驱动不可用，请重新下载或选择客体现有驱动" }
            }
            DesktopSession(context, preset?.applyTo(settings) ?: settings, distribution, preset, driver) { mediaForeground }
        }
            .onFailure { message(it.localizedMessage) }.getOrNull()
    }

    fun startDesktop(desktop: DesktopSession) = start(desktop = desktop)

    fun start(command: List<String> = listOf("/bin/sh", "-i"), desktop: DesktopSession? = null) {
        val distribution = state.value.selected ?: return
        if (session?.isActive == true || command.isEmpty()) return
        val requested = distribution.runtime(desktop?.settings?.runtime ?: state.value.settings.runtime)
        state.update { it.copy(running = true, status = null, logs = "") }
        session = scope.launch(Dispatchers.IO) {
            var exitCode: Int? = null
            try {
                val request = SessionRequest(distribution, store.rootfs(distribution), command, desktop = desktop)
                val modes = if (requested == RuntimeMode.Auto) listOf(RuntimeMode.Chroot, RuntimeMode.PRoot) else listOf(requested)
                for (mode in modes) {
                    if (!state.value.running) break
                    append("启动 ${mode.label} · ${distribution.name}")
                    desktop?.deviceFailure?.let { append("设备桥接未启动 · $it") }
                    desktop?.driver?.let { append("Mesa · ${it.label} · ${it.target}") }
                    val sample = if (mode == RuntimeMode.PRoot) access.procSnapshot() else emptyMap()
                    val proc = if (mode == RuntimeMode.PRoot) {
                        java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "ws-proc-").toFile().apply {
                            for (name in procNames) File(this, name).writeText(sample[name].orEmpty())
                        }
                    } else null
                    if (proc != null && "stat" !in sample) append("Android CPU 统计等待 Shizuku 授权")
                    var updater: Job? = null
                    val process = try {
                        val needsSoftware = mode == RuntimeMode.PRoot && desktop?.gpuDevice?.let {
                            !File(it).let { device -> device.canRead() && device.canWrite() }
                        } == true
                        if (needsSoftware) append("PRoot 使用 Mesa 软件渲染")
                        val args = desktop?.command(mode, softwareFallback = needsSoftware) ?: command
                        engines.getValue(mode).start(request.copy(procSnapshot = proc, command = args)).start()
                    } catch (error: Exception) {
                        proc?.deleteRecursively()
                        append(error.localizedMessage ?: "启动失败")
                        continue
                    }
                    var initialized = mode == RuntimeMode.PRoot
                    SessionHandle(process).use { current ->
                        handle = current
                        try {
                            if (!state.value.running) current.close()
                            if (proc != null) updater = scope.launch(Dispatchers.IO) {
                                var previous = sample
                                while (true) {
                                    delay(750)
                                    val current = access.procSnapshot()
                                    for (name in procNames) {
                                        val text = current[name]
                                        if (text == previous[name]) continue
                                        val atomic = AtomicFile(File(proc, name))
                                        val output = atomic.startWrite()
                                        try {
                                            output.write(text.orEmpty().toByteArray())
                                            atomic.finishWrite(output)
                                        } catch (error: Exception) {
                                            atomic.failWrite(output)
                                            throw error
                                        }
                                    }
                                    if ("stat" in current && "stat" !in previous) append("Shizuku CPU 统计已接入")
                                    previous = current
                                }
                            }
                            process.inputStream.bufferedReader().useLines { lines ->
                                lines.forEach { line ->
                                    if (line == "WORKSPACE_READY chroot") initialized = true
                                    append(line)
                                }
                            }
                        } finally {
                            handle = null
                            updater?.cancel()
                            updater?.join()
                            proc?.deleteRecursively()
                        }
                    }
                    if (!process.isAlive) {
                        val code = process.waitFor()
                        exitCode = code
                        append("${mode.label} 退出 $code")
                        if (initialized || code == 0 || !state.value.running) break
                    } else break
                }
            } catch (error: Exception) { append(error.localizedMessage ?: "启动失败") }
            finally {
                runCatching { store.saveLog(state.value.logs) }
                state.update {
                    val failed = it.running && exitCode != 0
                    it.copy(running = false, status = if (failed) {
                        exitCode?.let { code -> "会话退出 $code · 详见下方日志" } ?: "无法启动 · 详见下方日志"
                    } else it.status)
                }
            }
        }
    }

    fun send(command: String) {
        scope.launch(Dispatchers.IO) {
            runCatching { handle?.send(command) }.onFailure { append(it.localizedMessage ?: "命令发送失败") }
        }
    }

    fun stop() {
        state.update { it.copy(running = false) }
        handle?.close()
    }

    fun append(line: String) = state.update { it.copy(logs = (it.logs + line + "\n").takeLast(30000)) }
    fun message(value: String?) = state.update { it.copy(status = value) }

    override fun close() {
        stop()
        scope.cancel()
        access.close()
    }
}
