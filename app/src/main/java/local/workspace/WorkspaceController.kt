package local.workspace

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.util.AtomicFile
import local.workspace.bridge.ShizukuAccess
import local.workspace.bridge.SystemBusBridge
import local.workspace.bridge.UsbAccess
import local.workspace.preset.GuestPreset
import local.workspace.preset.GuestConfiguration
import local.workspace.preset.GuestAction
import local.workspace.preset.GuestActionKind
import local.workspace.preset.PresetInstaller
import local.workspace.preset.RuntimePackages
import local.workspace.driver.DriverDevice
import local.workspace.driver.MesaDepot
import local.workspace.driver.MesaGpu
import local.workspace.driver.MesaInstall
import local.workspace.driver.MesaRelease
import local.workspace.driver.MesaSource
import local.workspace.model.Distribution
import local.workspace.model.DesktopOverlayMemory
import local.workspace.model.defaultGuestUsername
import local.workspace.model.GuestArchitecture
import local.workspace.model.Appearance
import local.workspace.font.FontDepot
import local.workspace.font.NerdFont
import local.workspace.appearance.OnlinePalette
import local.workspace.appearance.OnlinePaletteDepot
import local.workspace.font.WorkspaceFont
import local.workspace.model.ProbePreset
import local.workspace.model.RuntimeMode
import local.workspace.model.Settings
import local.workspace.runtime.ChrootEngine
import local.workspace.runtime.DesktopSession
import local.workspace.runtime.GuestReadiness
import local.workspace.runtime.GuestNotice
import local.workspace.runtime.GuestOutput
import local.workspace.runtime.LaunchReadiness
import local.workspace.runtime.ReadinessCheck
import local.workspace.runtime.ReadinessReport
import local.workspace.runtime.PRootBinaries
import local.workspace.runtime.PRootBinaryState
import local.workspace.runtime.PRootSource
import local.workspace.runtime.QemuBinaries
import local.workspace.runtime.QemuState
import local.workspace.runtime.RootlessEngine
import local.workspace.runtime.SessionHandle
import local.workspace.runtime.SessionRequest
import local.workspace.runtime.chrootCheck
import local.workspace.runtime.isBusStatus
import local.workspace.runtime.systemBusCheck
import local.workspace.store.WorkspaceStore
import local.workspace.store.SessionLogEntry
import local.workspace.store.InstallCheckpoint
import local.workspace.store.InstallStep
import local.workspace.store.RootfsInstall
import local.workspace.store.RootfsImage
import local.workspace.store.RootfsDepot
import local.workspace.store.RootfsRelease
import local.workspace.store.RootfsSource
import local.workspace.terminal.TerminalBuffer
import local.workspace.update.AppUpdates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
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
    val shizuku: String = tr(R.string.text_shizuku_not_connected),
    val shizukuAuthorized: Boolean = false,
    val logs: String = "",
    val drivers: DriverState = DriverState(),
    val rootfs: RootfsState = RootfsState(),
    val terminal: TerminalBuffer? = null,
    val defaults: Settings = Settings(),
    val settingsRevision: Int = 0,
    val logHistory: List<SessionLogEntry> = emptyList(),
    val appearance: Appearance = Appearance(),
    val fonts: List<WorkspaceFont> = emptyList(),
    val fontProgress: String? = null,
    val probeSettings: Settings = Settings(),
    val readiness: ReadinessReport? = null,
    val lastLaunch: LaunchReadiness? = null,
    val desktopResult: Pair<String, Boolean>? = null,
    val prootBinaries: PRootBinaryState = PRootBinaryState(),
    val qemu: QemuState = QemuState(),
)

internal data class RootfsState(
    val releases: Map<RootfsSource, List<RootfsRelease>> = emptyMap(),
    val errors: Map<RootfsSource, String> = emptyMap(),
    val loading: Set<RootfsSource> = emptySet(),
    val install: RootfsInstall? = null,
    val installVisible: Boolean = false,
    val installFailed: Boolean = false,
    val installError: String? = null,
    val progress: Float? = null,
    val installStep: InstallStep? = null,
    val installTerminal: TerminalBuffer? = null,
)

internal data class DriverState(
    val installed: List<MesaInstall> = emptyList(),
    val device: DriverDevice? = null,
    val removing: Boolean = false,
    val catalogs: Map<MesaSource, DriverCatalog> = emptyMap(),
    val progress: String? = null,
    val error: String? = null,
)

internal data class DriverCatalog(
    val releases: List<MesaRelease> = emptyList(),
    val nextPage: Int? = null,
    val error: String? = null,
)

internal class WorkspaceController(private val context: Context) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val chroot = ChrootEngine(context)
    private val store = WorkspaceStore(context.filesDir, File(context.applicationInfo.nativeLibraryDir), chroot::eraseManagedRootfs)
    private val depot = MesaDepot(context.filesDir)
    private val fonts = FontDepot(context.filesDir)
    private val onlinePalettes = OnlinePaletteDepot()
    private val rootfsDepot = RootfsDepot()
    private val prootBinaries = PRootBinaries(context)
    private val qemu = QemuBinaries(context)
    private val proot = RootlessEngine(context, binaries = prootBinaries, qemu = qemu)
    private val experimental = RootlessEngine(context, RuntimeMode.Experimental)
    private val engines = listOf(chroot, proot, experimental).associateBy { it.mode }
    private val installer = PresetInstaller(context)
    private val guestReadiness = GuestReadiness(context.cacheDir)
    private val desktopOverlayMemory = context.getSharedPreferences("desktop-overlays", Context.MODE_PRIVATE)
    private val workbenchVisible = MutableStateFlow(false)
    private var readinessJob: Job? = null
    private var readinessRequest = 0L
    private var checkingTarget: ReadinessTarget? = null

    private data class ReadinessTarget(
        val containerId: String,
        val storageId: String,
        val settingsRevision: Int,
        val shizukuAuthorized: Boolean,
        val prootSource: PRootSource,
        val prootVersion: String?,
        val emulatorVersion: String?,
    )

    private fun WorkspaceState.readinessTarget() = selected?.takeUnless { running || importing }?.let { distribution ->
        ReadinessTarget(distribution.id, distribution.storageId, settingsRevision, shizukuAuthorized,
            prootBinaries.selected, prootBinaries.installed[prootBinaries.selected], qemu.installed[distribution.architecture])
    }

    fun workbenchVisible(visible: Boolean) {
        workbenchVisible.value = visible
    }

    fun desktopOverlays(containerId: String): DesktopOverlayMemory =
        desktopOverlayMemory.getString(containerId, null)?.let {
            runCatching { DesktopOverlayMemory.decode(JSONObject(it)) }.getOrNull()
        } ?: DesktopOverlayMemory()

    fun rememberDesktopOverlays(containerId: String, value: DesktopOverlayMemory) {
        desktopOverlayMemory.edit().putString(containerId, value.encode().toString()).apply()
    }
    val guestPresets by lazy {
        runCatching { context.assets.open("presets/index.json").bufferedReader().use { GuestPreset.index(it.readText()) } }
    }
    @Volatile private var rootConfirmed = false
    val state = MutableStateFlow(WorkspaceState())
    private val access = ShizukuAccess(context) { value, authorized ->
        state.update { it.copy(shizuku = value, shizukuAuthorized = authorized) }
    }
    val usb = UsbAccess(context)
    @Volatile private var handle: SessionHandle? = null
    private val terminalInput = Channel<Pair<SessionHandle, (SessionHandle) -> Unit>>(256)
    private val noticeQueue = Channel<String>(Channel.BUFFERED)
    val notices = noticeQueue.receiveAsFlow()
    val appUpdates = AppUpdates(context, scope, ::message)
    @Volatile var mediaForeground = false
        set(value) {
            field = value
            usb.foreground(value)
        }
    private var session: Job? = null
    private var rootfsDownload: Job? = null

    fun refreshPRootBinaries() = updatePRootBinaries { prootBinaries.latest() }

    fun installPRootBinary() {
        val release = state.value.prootBinaries.latest ?: return
        updatePRootBinaries { prootBinaries.install(release); release }
    }

    fun importPRootBinary(uri: Uri) =
        updatePRootBinaries { prootBinaries.import(uri); state.value.prootBinaries.latest }

    fun selectPRootBinary(source: PRootSource) =
        updatePRootBinaries { prootBinaries.select(source); state.value.prootBinaries.latest }

    fun importQemu(architecture: GuestArchitecture, uri: Uri) {
        val previous = state.value.qemu
        if (previous.importing) return
        state.update { it.copy(qemu = previous.copy(importing = true, error = null)) }
        scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { qemu.import(architecture, uri) } }
            state.update { it.copy(qemu = qemu.state().copy(error = result.exceptionOrNull()?.localizedMessage)) }
        }
    }

    private fun updatePRootBinaries(operation: () -> local.workspace.runtime.PRootRelease?) {
        val previous = state.value.prootBinaries
        if (previous.busy) return
        state.update { it.copy(prootBinaries = previous.copy(busy = true, error = null)) }
        scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { operation() } }
            val current = prootBinaries.state().copy(
                latest = result.getOrNull() ?: previous.latest,
                error = result.exceptionOrNull()?.localizedMessage,
            )
            state.update { it.copy(prootBinaries = current) }
        }
    }

    fun rootfsCatalog(source: RootfsSource, refresh: Boolean = false) {
        val catalog = state.value.rootfs
        if (source in catalog.loading || (!refresh && source in catalog.releases)) return
        state.update { it.copy(rootfs = it.rootfs.copy(loading = it.rootfs.loading + source,
            errors = it.rootfs.errors - source)) }
        scope.launch {
            try {
                val releases = runInterruptible(Dispatchers.IO) { rootfsDepot.catalog(source, refresh) }
                check(releases.isNotEmpty()) { tr(R.string.workspace_rootfs_unavailable_arch) }
                state.update { it.copy(rootfs = it.rootfs.copy(releases = it.rootfs.releases + (source to releases))) }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                state.update { it.copy(rootfs = it.rootfs.copy(errors = it.rootfs.errors +
                    (source to (error.localizedMessage ?: tr(R.string.workspace_rootfs_catalog_error))))) }
            } finally {
                state.update { it.copy(rootfs = it.rootfs.copy(loading = it.rootfs.loading - source)) }
            }
        }
    }

    fun downloadRootfs(release: RootfsRelease, preset: GuestPreset?, runtime: RuntimeMode, username: String,
        installRuntimePackages: Boolean,
    ): Boolean {
        if (!canStartRootfsWork() || state.value.rootfs.install != null) return false
        installRootfs(RootfsInstall(preset?.name ?: release.name, RootfsImage.from(release),
            preset?.configuration ?: GuestConfiguration(), runtime, guestUsername = username,
            installRuntimePackages = installRuntimePackages && RuntimePackages.forDistribution(release.distroId) != null))
        return true
    }

    private fun canStartRootfsWork() = !state.value.importing && !state.value.running && session?.isActive != true

    private fun newInstallTerminal() = TerminalBuffer(readOnly = true, onResize = installer::resize) {}

    private fun installRootfs(plan: RootfsInstall, resume: Boolean = false) {
        val previous = state.value.rootfs.installTerminal
        val output = if (resume && previous != null) previous else newInstallTerminal()
        if (output !== previous) previous?.close()
        val guestSteps = (plan.configuration.recipe?.steps ?: 0) + if (plan.installRuntimePackages) 1 else 0
        val total = 4 + guestSteps
        var nextStage = 0
        var reachedGuest = false
        fun stage(label: String, guestCommand: Boolean = false) {
            reachedGuest = reachedGuest || guestCommand
            val step = InstallStep(++nextStage, total, label, reachedGuest)
            runCatching { store.rememberRootfs(InstallCheckpoint(plan, step)) }
            output.clearProgress()
            state.update { it.copy(rootfs = it.rootfs.copy(installStep = step, progress = null)) }
        }
        fun record(bytes: ByteArray, length: Int) {
            output.feed(bytes, length)
            runCatching { store.installTranscript.append(bytes, length) }
        }
        state.update { it.copy(importing = true, rootfs = it.rootfs.copy(install = plan, installVisible = true,
            installFailed = false, installError = null, progress = null, installStep = null, installTerminal = output)) }
        rootfsDownload = scope.launch {
            try {
                runInterruptible(Dispatchers.IO) {
                    if (!resume) store.installTranscript.reset()
                    store.rememberRootfs(InstallCheckpoint(plan))
                }
                readinessJob?.cancelAndJoin()
                val installed = runInterruptible(Dispatchers.IO) {
                    val alreadyInstalled = store.publishedRootfs(plan)
                    if (alreadyInstalled != null) return@runInterruptible alreadyInstalled
                    if (plan.runtimePin == RuntimeMode.Chroot && guestSteps > 0)
                        chroot.requireSuperuser()
                    stage(tr(R.string.workspace_install_download))
                    var lastPercent = -1
                    val archive = rootfsDepot.acquire(store.images, plan.image, { count, size ->
                        val percent = size?.let { (count * 100 / it).toInt().coerceIn(0, 100) }
                        if (percent != null && lastPercent != percent) {
                            lastPercent = percent
                            state.update { it.copy(rootfs = it.rootfs.copy(progress = percent / 100f)) }
                        }
                    }, verifying = { stage(tr(R.string.workspace_install_verify)) })
                    stage(tr(R.string.workspace_install_unpack))
                    store.install(plan, archive, downloadNameservers(),
                        provision = { distribution, rootfs ->
                            val mode = when (val pin = distribution.runtime(RuntimeMode.PRoot)) {
                                RuntimeMode.Auto -> RuntimeMode.PRoot
                                else -> pin
                            }
                            installer.install(engines.getValue(mode), distribution, rootfs, output, ::record) { step ->
                                stage(tr(R.string.workspace_guest_preset_provisioning, step), guestCommand = true)
                            }
                            if (mode == RuntimeMode.Chroot && guestSteps > 0)
                                rootConfirmed = true
                        },
                        onPublish = { stage(tr(R.string.workspace_install_publish)) })
                }
                finishInstall(plan, installed)
            } catch (error: kotlinx.coroutines.CancellationException) {
                runCatching { store.publishedRootfs(plan)?.let { finishInstall(plan, it) } }
                throw error
            } catch (error: Exception) {
                val detail = (error.localizedMessage ?: tr(R.string.workspace_rootfs_install_error))
                    .replace("\r\n", "\n").replace("\n", "\r\n").trim()
                val bytes = "\r\n$detail\r\n".encodeToByteArray()
                val step = state.value.rootfs.installStep
                withContext(Dispatchers.IO) {
                    record(bytes, bytes.size)
                    runCatching { store.rememberRootfs(InstallCheckpoint(plan, step, failed = true, error = detail.take(1000))) }
                }
                state.update { it.copy(rootfs = it.rootfs.copy(installFailed = true, installError = detail.take(1000))) }
            } finally {
                output.clearProgress()
                state.update { it.copy(importing = false, rootfs = it.rootfs.copy(progress = null)) }
            }
        }
    }

    private fun finishInstall(plan: RootfsInstall, installed: Distribution) {
        val before = state.value.selected
        if (plan.targetId == null && installed.guestUsername.isNotEmpty()) {
            val settings = store.settings(installed)
            if (settings.guestUsername.ifEmpty { defaultGuestUsername } != installed.guestUsername) {
                store.save(settings.copy(guestUsername = installed.guestUsername), installed)
            }
        }
        if (plan.targetId == null || before?.id == plan.targetId) store.select(installed)
        val distributions = store.distributions()
        val selected = store.selected(distributions)
        store.forgetRootfs(plan)
        val output = state.value.rootfs.installTerminal
        state.update { it.copy(distributions = distributions, selected = selected, settings = store.settings(selected),
            readiness = null, desktopResult = it.desktopResult?.takeUnless { result -> result.first == installed.id },
            lastLaunch = it.lastLaunch?.takeUnless { launch -> launch.distributionId == installed.id },
            rootfs = it.rootfs.copy(install = null, installVisible = false, installStep = null, installTerminal = null)) }
        output?.close()
        message(when {
            plan.targetId != null -> tr(R.string.workspace_reset_complete, installed.name)
            plan.image.remote == null -> tr(R.string.text_root_filesystem_imported)
            else -> tr(R.string.text_root_filesystem_downloaded, installed.name)
        })
    }

    fun showRootfsInstall() {
        if (state.value.rootfs.install == null) return
        val output = state.value.rootfs.installTerminal ?: newInstallTerminal().also {
            val log = store.installTranscript.read()
            if (log.isNotEmpty()) it.feed(log, log.size)
        }
        state.update { it.copy(rootfs = it.rootfs.copy(installVisible = true, installTerminal = output)) }
    }

    fun hideRootfsInstall() {
        state.update { it.copy(rootfs = it.rootfs.copy(installVisible = false)) }
    }

    fun pauseRootfsInstall() { rootfsDownload?.cancel() }

    fun resumeRootfsInstall() {
        if (!canStartRootfsWork()) return
        state.value.rootfs.install?.let { installRootfs(it, resume = true) }
    }

    fun discardRootfsInstall() {
        val plan = state.value.rootfs.install ?: return
        if (!canStartRootfsWork()) return
        state.update { it.copy(importing = true) }
        scope.launch {
            try {
                runInterruptible(Dispatchers.IO) { store.discardInstall(plan) }
                state.value.rootfs.installTerminal?.close()
                state.update { it.copy(rootfs = it.rootfs.copy(install = null, installVisible = false,
                    installFailed = false, installError = null, installStep = null, installTerminal = null)) }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                message(error.localizedMessage)
            } finally {
                state.update { it.copy(importing = false) }
            }
        }
    }

    private fun downloadNameservers(): List<String> {
        val addresses = runCatching {
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            connectivity.getLinkProperties(connectivity.activeNetwork)?.dnsServers.orEmpty()
        }.getOrDefault(emptyList())
        return addresses.filterNot { it.isLoopbackAddress || it.isAnyLocalAddress || it.isLinkLocalAddress }
            .mapNotNull { it.hostAddress?.substringBefore('%') }.distinct().take(3)
            .ifEmpty { listOf("1.1.1.1", "8.8.8.8") }
    }

    init {
        scope.launch { state.map { it.settings.devices }.distinctUntilChanged().collect(usb::configure) }
        scope.launch(Dispatchers.IO) {
            for ((session, command) in terminalInput) if (handle === session)
                runCatching { command(session) }
        }
        runCatching {
            val distributions = store.distributions()
            val selected = store.selected(distributions)
            val installedDrivers = depot.installed()
            val defaultDriver = store.settings().mesaPackage
            installedDrivers.firstOrNull { it.distributionSpecific && it.id == defaultDriver }?.let { legacy ->
                store.scopeCachedDriver(legacy.id, distributions.filter(legacy::supports))
            }
            val defaults = store.settings()
            val checkpoint = runCatching { store.pendingRootfs() }.getOrNull()
            state.value = WorkspaceState(store.settings(selected), distributions, selected, shizuku = state.value.shizuku,
                shizukuAuthorized = state.value.shizukuAuthorized, logs = store.lastLog(),
                drivers = DriverState(installed = installedDrivers), defaults = defaults,
                logHistory = store.logs(), appearance = store.appearance(), fonts = fonts.installed(),
                probeSettings = store.probeSettings(defaults), prootBinaries = prootBinaries.state(), qemu = qemu.state(),
                rootfs = RootfsState(install = checkpoint?.plan, installStep = checkpoint?.step,
                    installFailed = checkpoint?.failed == true, installError = checkpoint?.error))
            scope.launch(Dispatchers.IO) { runCatching { store.purgeRemoved() }.onFailure { message(it.localizedMessage) } }
        }.onFailure { message(it.localizedMessage) }
        scope.launch {
            combine(state, workbenchVisible) { current, visible ->
                if (visible) current.readinessTarget() else null
            }.distinctUntilChanged().collect { target ->
                if (target != null) refreshReadiness()
                else if (readinessJob?.isActive == true) {
                    readinessRequest++
                    readinessJob?.cancel()
                    state.update { it.copy(readiness = it.readiness?.takeUnless(ReadinessReport::checking)) }
                }
            }
        }
    }

    fun select(distribution: Distribution) {
        runCatching { store.settings(distribution).also { store.select(distribution) } }
            .onSuccess { settings -> state.update { it.copy(selected = distribution, settings = settings) } }
            .onFailure { message(it.localizedMessage) }
    }
    fun shizuku() = access.connect()

    fun detectDriverDevice() {
        if (state.value.drivers.device != null) return
        scope.launch(Dispatchers.IO) {
            val device = DriverDevice.detect
            state.update { it.copy(drivers = it.drivers.copy(device = device)) }
        }
    }

    fun refreshDrivers(source: MesaSource) = loadDrivers(source, refresh = true)

    fun olderDrivers(source: MesaSource) = loadDrivers(source, refresh = false)

    private fun loadDrivers(source: MesaSource, refresh: Boolean) = driverWork(tr(R.string.driver_check_releases)) {
        val existing = state.value.drivers.catalogs[source] ?: DriverCatalog()
        val first = if (refresh) 1 else existing.nextPage ?: return@driverWork
        // Load recent versions on entry and continue paging as the user opens more results.
        val count = if (refresh) 3 else 1
        var catalog = if (refresh) DriverCatalog(nextPage = first) else existing
        try {
            repeat(count) {
                val page = catalog.nextPage ?: return@repeat
                val batch = runInterruptible(Dispatchers.IO) { depot.releases(source, page) }
                catalog = DriverCatalog((catalog.releases + batch.releases).distinctBy { it.file.url },
                    nextPage = if (batch.more) page + 1 else null)
                publishCatalog(source, catalog)
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            val available = if (catalog.releases.isEmpty()) existing else catalog
            publishCatalog(source, available.copy(error = error.localizedMessage ?: tr(R.string.text_driver_action_failed)))
        }
    }

    private fun publishCatalog(source: MesaSource, catalog: DriverCatalog) {
        state.update { it.copy(drivers = it.drivers.copy(catalogs = it.drivers.catalogs + (source to catalog))) }
    }

    fun downloadDriver(release: MesaRelease) = driverWork(tr(R.string.text_download_1, release.tag)) {
        var reported = -1L
        val result = runInterruptible(Dispatchers.IO) {
            depot.download(release) { bytes ->
                val percent = bytes * 100 / release.bytes
                if (percent != reported) {
                    reported = percent
                    state.update { it.copy(drivers = it.drivers.copy(progress = tr(R.string.text_downloading_1_2, release.tag, percent))) }
                }
            }
        }
        savedDriver(result)
    }

    fun importDriver(uri: Uri, target: String, gpu: MesaGpu, architecture: GuestArchitecture) = driverWork(tr(R.string.text_verify_local_driver)) {
        val result = runInterruptible(Dispatchers.IO) {
            requireNotNull(context.contentResolver.openInputStream(uri)).use { depot.import(it, target, gpu, architecture) }
        }
        savedDriver(result)
    }

    fun removeDriver(install: MesaInstall) {
        if (state.value.running || state.value.importing) return
        driverWork(tr(R.string.driver_removing)) {
            state.update { it.copy(drivers = it.drivers.copy(removing = true)) }
            try {
                runInterruptible(Dispatchers.IO) {
                    store.forgetDriver(install.id)
                    depot.remove(install.id)
                }
            } finally {
                state.update { it.copy(drivers = it.drivers.copy(installed = depot.installed(), removing = false)) }
                reloadSettings()
            }
        }
    }

    fun installDriverRuntimePackages(distribution: Distribution) {
        if (!canStartRootfsWork() || state.value.rootfs.install != null ||
            RuntimePackages.forDistribution(distribution.release?.id) == null) return
        driverWork(tr(R.string.workspace_install_runtime_packages)) {
            state.update { it.copy(importing = true) }
            val output = newInstallTerminal()
            val log = StringBuilder()
            try {
                runInterruptible(Dispatchers.IO) {
                    val preferred = distribution.runtime(store.settings(distribution).runtime)
                    val mode = if (preferred == RuntimeMode.Auto) RuntimeMode.PRoot else preferred
                    installer.installRuntimePackages(engines.getValue(mode), distribution, store.rootfs(distribution),
                        output, { bytes, length ->
                            synchronized(log) {
                                log.append(String(bytes, 0, length, Charsets.UTF_8))
                                if (log.length > 8192) log.delete(0, log.length - 8192)
                            }
                        })
                }
                message(tr(R.string.workspace_runtime_packages_installed))
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                val detail = synchronized(log) { log.lineSequence().filter(String::isNotBlank).toList().takeLast(5).joinToString("\n") }
                throw IllegalStateException(detail.ifBlank { error.localizedMessage }, error)
            } finally {
                output.close()
                state.update { it.copy(importing = false) }
            }
        }
    }

    fun exportDriver(uri: Uri, install: MesaInstall) {
        val archive = install.downloadFile ?: return
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    archive.inputStream().use { input ->
                        requireNotNull(context.contentResolver.openOutputStream(uri)).use { output -> input.copyTo(output) }
                    }
                }
            }.onSuccess { message(tr(R.string.driver_exported)) }.onFailure { message(it.localizedMessage) }
        }
    }

    private fun savedDriver(install: MesaInstall) {
        state.update { it.copy(drivers = it.drivers.copy(installed = depot.installed())) }
        message(tr(R.string.text_1_cached, install.label))
    }

    private fun driverWork(label: String, work: suspend () -> Unit) {
        if (state.value.drivers.progress != null) return
        state.update { it.copy(drivers = it.drivers.copy(progress = label, error = null)) }
        scope.launch {
            try {
                work()
            } catch (error: Exception) {
                state.update { it.copy(drivers = it.drivers.copy(error = error.localizedMessage ?: tr(R.string.text_driver_action_failed))) }
            } finally {
                state.update { it.copy(drivers = it.drivers.copy(progress = null)) }
            }
        }
    }

    fun saveAppearance(appearance: Appearance) {
        runCatching { store.saveAppearance(appearance) }
            .onSuccess { state.update { it.copy(appearance = appearance) } }
            .onFailure { message(it.localizedMessage) }
    }

    fun rememberTerminalZoom(size: Int, interfaceSize: Int) {
        val appearance = state.value.appearance
        if (!appearance.rememberTerminalZoom) return
        val value = size.takeUnless { it == interfaceSize } ?: 0
        if (appearance.terminalFontSizeSp != value) saveAppearance(appearance.copy(terminalFontSizeSp = value))
    }

    suspend fun onlineFonts(refresh: Boolean) = runInterruptible(Dispatchers.IO) { fonts.catalog(refresh) }

    suspend fun onlineTerminalSchemes(refresh: Boolean) =
        runInterruptible(Dispatchers.IO) { onlinePalettes.catalog(refresh) }

    suspend fun loadTerminalScheme(entry: OnlinePalette) = runInterruptible(Dispatchers.IO) { onlinePalettes.load(entry) }

    fun downloadFont(family: NerdFont) = fontWork(family.label, terminal = true) {
        var last = -1
        fonts.download(family) { percent ->
            if (last != percent) {
                last = percent
                state.update { it.copy(fontProgress = tr(R.string.text_downloading_1_2, family.label, percent)) }
            }
        }
    }

    fun importFont(uri: Uri, terminal: Boolean) = fontWork(tr(R.string.font_import), terminal) {
        val label = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
            .substringBeforeLast('.').filterNot(Char::isISOControl).take(80).ifBlank { tr(R.string.font_custom) }
        requireNotNull(context.contentResolver.openInputStream(uri)).use { fonts.import(it, label, terminal) }
    }

    private fun fontWork(label: String, terminal: Boolean, install: () -> WorkspaceFont) {
        if (state.value.fontProgress != null) return
        state.update { it.copy(fontProgress = label) }
        scope.launch {
            try {
                val installed = runInterruptible(Dispatchers.IO, install)
                state.update { it.copy(fonts = fonts.installed()) }
                val appearance = state.value.appearance
                saveAppearance(if (terminal) appearance.withTerminalFont(installed.id)
                    else appearance.copy(interfaceFont = installed.id))
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                message(error.localizedMessage ?: tr(R.string.font_invalid_file))
            } finally {
                state.update { it.copy(fontProgress = null) }
            }
        }
    }

    fun saveProbeSettings(value: Settings) {
        runCatching { store.saveProbeSettings(value) }
            .onSuccess { state.update { it.copy(probeSettings = value) } }
            .onFailure { message(it.localizedMessage) }
    }

    fun beginDisplayProbe() {
        state.update { it.copy(logs = "") }
    }

    fun completeDisplayProbe(started: Long, result: String) {
        append(result)
        val entry = SessionLogEntry(started, tr(R.string.text_display_probe), state.value.logs)
        scope.launch(Dispatchers.IO) { archive(entry) }
    }

    private fun archive(entry: SessionLogEntry) {
        runCatching { store.saveLog(entry) }
            .onSuccess { history -> state.update { it.copy(logHistory = history) } }
            .onFailure { message(it.localizedMessage) }
    }

    fun probeConfiguration(index: Int? = null): Settings {
        val current = state.value
        val profile = index?.let { current.defaults.retainedProbeProfiles.getOrNull(it) }
        return profile?.let { ProbePreset(it).applyTo(current.probeSettings) } ?: current.probeSettings
    }

    fun storeProbeProfile(index: Int?, profile: JSONObject) {
        val profiles = state.value.defaults.retainedProbeProfiles.toMutableList()
        val record = profile.toString()
        if (index != null && index in profiles.indices) profiles[index] = record
        else {
            if (profiles.size >= 500) {
                message(tr(R.string.text_configuration_must_contain_1_to_500_probe_profiles))
                return
            }
            profiles += record
        }
        save(state.value.defaults.copy(retainedProbeProfiles = profiles), announce = false)
    }

    fun settingsFor(distribution: Distribution) = store.settings(distribution)

    fun hasOverrides(distribution: Distribution) = store.hasOverrides(distribution)

    fun save(settings: Settings, announce: Boolean = true, distribution: Distribution? = null) {
        runCatching { store.save(settings, distribution) }
            .onSuccess {
                reloadSettings()
                if (announce) message(tr(R.string.text_configuration_saved))
            }
            .onFailure { message(it.localizedMessage) }
    }

    fun saveGuestConfiguration(distribution: Distribution, value: GuestConfiguration): Boolean =
        updateContainerMetadata(distribution) { store.saveConfiguration(distribution, value) }

    fun pinRuntime(distribution: Distribution, mode: RuntimeMode?) {
        updateContainerMetadata(distribution) { store.pinRuntime(distribution, mode) }
    }

    private fun updateContainerMetadata(distribution: Distribution, update: () -> Unit): Boolean {
        if (!canStartRootfsWork() || state.value.rootfs.install?.targetId == distribution.id) return false
        return runCatching {
            update()
            val entries = store.distributions()
            val selected = store.selected(entries)
            state.update { it.copy(distributions = entries, selected = selected, settings = store.settings(selected),
                settingsRevision = it.settingsRevision + 1, readiness = null) }
        }.onFailure { message(it.localizedMessage ?: tr(R.string.container_config_invalid)) }.isSuccess
    }

    fun resetContainerSettings(distribution: Distribution) {
        runCatching { store.reset(distribution) }.onSuccess { reloadSettings() }.onFailure { message(it.localizedMessage) }
    }

    private fun reloadSettings() {
        state.update { current ->
            current.copy(settings = store.settings(current.selected), defaults = store.settings(),
                settingsRevision = current.settingsRevision + 1)
        }
    }

    fun importRootfs(uri: Uri, name: String, username: String, installRuntimePackages: Boolean) {
        if (!canStartRootfsWork() || state.value.rootfs.install != null) return
        captureRootfs(uri) { image -> RootfsInstall(name, image, guestUsername = username,
            installRuntimePackages = installRuntimePackages) }
    }

    fun deleteContainer(distribution: Distribution) {
        if (!canStartRootfsWork() || state.value.rootfs.install?.targetId == distribution.id) return
        state.update { it.copy(importing = true) }
        scope.launch {
            try {
                readinessJob?.cancelAndJoin()
                runInterruptible(Dispatchers.IO) { store.remove(distribution) }
                desktopOverlayMemory.edit().remove(distribution.id).apply()
                message(tr(if (distribution.external == null) R.string.container_deleted else R.string.container_unlinked,
                    distribution.name))
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                message(error.localizedMessage ?: tr(R.string.container_delete_failed))
            } finally {
                val entries = store.distributions()
                val selected = store.selected(entries)
                if (state.value.selected?.id == distribution.id && selected != null && selected.id != distribution.id)
                    runCatching { store.select(selected) }.onFailure { message(it.localizedMessage) }
                state.update { it.copy(distributions = entries, selected = selected, settings = store.settings(selected),
                    importing = false, readiness = null, desktopResult = it.desktopResult?.takeUnless { result ->
                        result.first == distribution.id
                    }) }
            }
        }
    }

    fun resetContainer(distribution: Distribution, archive: Uri? = null) {
        if (!canStartRootfsWork() || state.value.rootfs.install != null || distribution.external != null) return
        val current = state.value.distributions.firstOrNull { it.id == distribution.id } ?: return
        fun resetPlan(image: RootfsImage) = RootfsInstall(current.name, image, current.configuration, current.runtimePin,
            targetId = current.id, retiredStorageId = current.storageId,
            expectedDistro = image.remote?.distroId ?: current.release?.id, guestUsername = current.guestUsername,
            installRuntimePackages = current.installRuntimePackages)
        val original = current.configuration.recipe?.rootfs?.let(RootfsImage::from) ?: current.image
        when {
            original != null -> installRootfs(resetPlan(original))
            archive != null -> captureRootfs(archive, ::resetPlan)
        }
    }

    private fun captureRootfs(uri: Uri, plan: (RootfsImage) -> RootfsInstall) {
        state.update { it.copy(importing = true) }
        scope.launch {
            val image = try {
                runInterruptible(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openInputStream(uri)).use(store.images::capture)
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                message(error.localizedMessage ?: tr(R.string.workspace_rootfs_install_error))
                null
            } finally {
                state.update { it.copy(importing = false) }
            }
            if (image != null) installRootfs(plan(image))
        }
    }

    fun attachRootfs(name: String, path: String, user: String) {
        if (state.value.importing) return
        state.update { it.copy(importing = true) }
        scope.launch {
            try {
                val entry = withContext(Dispatchers.IO) { store.attach(name, chroot.inspect(path, user)).also(store::select) }
                val settings = store.settings(entry)
                state.update { it.copy(distributions = store.distributions(), selected = entry, settings = settings) }
                message(tr(R.string.text_root_filesystem_linked_chroot_only))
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
                    require(data.size <= 524288) { tr(R.string.text_configuration_file_is_too_large) }
                    JSONObject(data.toString(Charsets.UTF_8))
                }
                if (json.has("profiles")) {
                    val rows = json.getJSONArray("profiles")
                    require(rows.length() <= 500 && (rows.length() > 0 || json.has("probe"))) {
                        tr(R.string.text_configuration_must_contain_1_to_500_probe_profiles)
                    }
                    val importedProbe = json.optJSONObject("probe")?.let(Settings::decode)
                    save(state.value.defaults.copy(retainedProbeProfiles = List(rows.length()) { rows.getJSONObject(it).toString() }))
                    importedProbe?.let(::saveProbeSettings)
                } else {
                    saveProbeSettings(Settings.decode(json.optJSONObject("probe") ?: json))
                }
            } catch (error: Exception) { message(error.localizedMessage) }
        }
    }

    fun export(uri: Uri) {
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter().use {
                        val current = state.value
                        it.write(JSONObject().put("probe", current.probeSettings.copy(retainedProbeProfiles = emptyList()).encode())
                            .put("profiles", org.json.JSONArray(current.defaults.retainedProbeProfiles.map(::JSONObject))).toString(2))
                    }
                }
            }.onSuccess { message(tr(R.string.text_configuration_exported)) }.onFailure { message(it.localizedMessage) }
        }
    }

    fun exportLog(uri: Uri, content: String) {
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(content) }
                }
            }.onSuccess { message(tr(R.string.text_session_log_exported)) }.onFailure { message(it.localizedMessage) }
        }
    }

    private fun launcherCheck(distribution: Distribution, mode: RuntimeMode, passed: Boolean? = true): ReadinessCheck {
        val architecture = distribution.architecture?.takeIf { it.emulator != null }
        val binary = prootBinaries.state().takeIf { mode == RuntimeMode.PRoot }
        val source = binary?.let { if (architecture == null) it.selected else PRootSource.Builtin }
        val version = if (binary != null && source != null) binary.installed[source] else null
        val description = buildList {
            add(tr(R.string.workspace_check_launcher_detail, mode.label))
            if (source != null) add(tr(source.title))
            if (architecture != null) add(tr(R.string.workspace_check_launcher_emulation, architecture.nameOnLinux))
        }.joinToString("\n")
        return ReadinessCheck("launcher", tr(R.string.workspace_check_launcher), passed, description,
            badge = version?.let { "$it@${mode.label}" } ?: mode.label)
    }

    private fun cpuCheck(mode: RuntimeMode, enabled: Boolean, sample: Map<String, String>): ReadinessCheck? {
        if (!mode.rootless) return null
        val passed = "stat" in sample
        val detail = when {
            !enabled -> R.string.workspace_check_cpu_disabled
            passed -> R.string.workspace_check_cpu_ready
            state.value.shizukuAuthorized -> R.string.workspace_check_cpu_unavailable
            else -> R.string.workspace_check_cpu_shizuku
        }
        return ReadinessCheck("host-cpu", tr(R.string.workspace_check_cpu), if (enabled) passed else null, tr(detail),
            evidence = sample.keys.takeIf { it.isNotEmpty() }?.joinToString("\n") { "/proc/$it" })
    }

    private fun createSystemBus(distribution: Distribution) =
        SystemBusBridge(context, distribution.external?.uid ?: android.os.Process.myUid(), access::radioSnapshot)

    fun refreshReadiness() {
        val current = state.value
        val target = current.readinessTarget() ?: return
        val distribution = current.selected ?: return
        if (readinessJob?.isActive == true && checkingTarget == target) return
        checkingTarget = target
        val configured = distribution.runtime(current.settings.runtime)
        val mode = if (configured == RuntimeMode.Auto) {
            if (rootConfirmed) RuntimeMode.Chroot else RuntimeMode.PRoot
        } else configured
        val requestId = ++readinessRequest
        val previous = readinessJob
        previous?.cancel()
        val launcher = launcherCheck(distribution, mode, passed = null)
        val actions = distribution.configuration.launch.orderedActions
        val pending = ReadinessReport(distribution.id, mode, checks = listOfNotNull(launcher,
            chrootCheck(null).takeIf { mode == RuntimeMode.Chroot }) + guestReadiness.checks(actions), checking = true)
        state.update { it.copy(readiness = pending) }
        readinessJob = scope.launch {
            previous?.join()
            val result = try {
                runInterruptible(Dispatchers.IO) {
                    val settings = current.settings
                    val account = store.sessionAccount(distribution, settings.guestUsername, prepare = false)
                    val devices = settings.devices
                    val bridge = if (devices.status) runCatching { createSystemBus(distribution) } else null
                    val sample = if (mode.rootless && devices.syncStats)
                        runCatching(access::procSnapshot).getOrDefault(emptyMap()) else emptyMap()
                    bridge?.getOrNull().use { systemBus ->
                        val request = SessionRequest(distribution, store.rootfs(distribution), systemBus = systemBus,
                        account = account, redirectPrivilegedPorts = current.settings.redirectPrivilegedPorts,
                        chrootDevices = settings.chrootDevices)
                        val result = guestReadiness.inspect(engines.getValue(mode), request, actions)
                        val extras = listOfNotNull(
                            if (systemBus == null) systemBusCheck(null, enabled = devices.status,
                                failure = bridge?.exceptionOrNull()?.localizedMessage.orEmpty().ifBlank {
                                    if (devices.status) tr(R.string.workspace_check_bus_bridge_failed) else null
                                }) else null,
                            cpuCheck(mode, devices.syncStats, sample),
                        )
                        result.copy(checks = listOf(launcher.copy(passed = true)) + result.checks + extras)
                    }
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                val failure = error.localizedMessage ?: tr(R.string.text_launch_failed)
                pending.copy(checking = false, detail = failure, checks = pending.checks.map { check ->
                    if (check.key == "launcher") check.copy(passed = false, evidence = failure) else check
                })
            }
            if (readinessRequest != requestId || state.value.readinessTarget() != target) return@launch
            val release = if (result.detectedRelease != null || result.releaseVersion != null) withContext(Dispatchers.IO) {
                runCatching { store.saveReadinessRelease(distribution, result.detectedRelease, result.releaseVersion) }.getOrNull()
            } else null
            if (readinessRequest != requestId || state.value.readinessTarget() != target) return@launch
            result.checks.firstOrNull { it.key == "chroot" }?.passed?.let { rootConfirmed = it }
            state.update { value ->
                if (value.selected?.id != distribution.id) value
                else value.copy(readiness = result, selected = release?.let { value.selected.copy(release = it) } ?: value.selected,
                    distributions = if (release == null) value.distributions else value.distributions.map { row ->
                        if (row.id == distribution.id) row.copy(release = release) else row
                    })
            }
        }
    }

    fun reportDesktop(ready: Boolean) {
        state.update { it.copy(desktopResult = it.selected?.id?.let { id -> id to ready }) }
    }

    fun prepareDesktop(presetIndex: Int? = null, action: GuestAction? = null): DesktopSession? {
        val distribution = state.value.selected ?: return null
        if (session?.isActive == true || state.value.importing || state.value.drivers.removing) return null
        val settings = state.value.settings
        return runCatching {
            require(presetIndex != null || (action?.kind == GuestActionKind.Wayland && action in distribution.configuration.launch.actions))
            val preset = presetIndex?.let { ProbePreset(settings.retainedProbeProfiles[it]) }
            val driver = settings.mesaPackage.takeIf { preset == null && it.isNotEmpty() }?.let {
                val installed = requireNotNull(depot.find(it)) { tr(R.string.text_cached_mesa_driver_is_unavailable_download_it_again_or_choose_a_g) }
                installed.takeIf {
                    it.supports(distribution) && (state.value.drivers.device?.let(it::accepts) != false)
                }.also { matching ->
                    if (matching == null) message(tr(R.string.driver_guest_incompatible))
                }
            }
            DesktopSession(context, preset?.applyTo(settings) ?: settings, distribution, preset, driver, rootConfirmed, action) {
                mediaForeground
            }
        }
            .onFailure { message(it.localizedMessage) }.getOrNull()
    }

    fun startDesktop(desktop: DesktopSession) = start(desktop = desktop)

    fun start(desktop: DesktopSession? = null, admin: Boolean = false, action: GuestAction? = null) {
        val distribution = state.value.selected ?: return
        if (session?.isActive == true || state.value.importing) return
        if (desktop == null && action == null &&
            ((admin && !distribution.configuration.launch.showAdminShell) ||
                (!admin && !distribution.canOpenUserShell))) return
        if (action != null && (action.kind != GuestActionKind.Terminal || action !in distribution.configuration.launch.actions)) return
        val terminalCommand = action?.command.takeIf { !admin && desktop == null }
        val command = if (terminalCommand == null) listOf("/bin/sh", "-i") else {
            listOf("/usr/bin/env") + terminalCommand.environment.map { (key, value) -> "$key=$value" } + terminalCommand.argv
        }
        val requested = distribution.runtime(desktop?.settings?.runtime ?: state.value.settings.runtime)
        val settings = desktop?.settings ?: state.value.settings
        val devices = settings.devices
        val syncStats = devices.syncStats
        val terminal = if (desktop == null) TerminalBuffer(onResize = { rows, columns ->
            handle?.let { terminalInput.trySend(it to { session -> session.resize(rows, columns) }) }
        }) { bytes ->
            handle?.let { terminalInput.trySend(it to { session -> session.send(bytes) }) }
        } else null
        val startedAt = System.currentTimeMillis()
        fun diagnostic(check: ReadinessCheck) = state.update { value ->
            val launch = value.lastLaunch
            if (launch?.startedAt != startedAt) value else {
                val existing = launch.checks.indexOfFirst { it.key == check.key }
                val checks = if (existing < 0) launch.checks + check
                    else launch.checks.toMutableList().apply { this[existing] = check }
                value.copy(lastLaunch = launch.copy(checks = checks))
            }
        }
        fun launchIssue(key: String, label: String, error: String) =
            diagnostic(ReadinessCheck(key, label, false, error))
        val previous = state.value.terminal
        readinessJob?.cancel()
        state.update { it.copy(running = true, logs = "", terminal = terminal,
            desktopResult = if (desktop != null) null else it.desktopResult,
            lastLaunch = LaunchReadiness(distribution.id, startedAt)) }
        previous?.close()
        session = scope.launch(Dispatchers.IO) {
            var exitCode: Int? = null
            var systemBus: SystemBusBridge? = null
            try {
                val account = if (admin || (desktop != null && desktop.action == null)) null
                    else store.sessionAccount(distribution, settings.guestUsername)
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
                val request = SessionRequest(distribution, store.rootfs(distribution), command, desktop = desktop,
                    admin = admin, systemBus = systemBus, workingDirectory = workingDirectory, account = account,
                    redirectPrivilegedPorts = settings.redirectPrivilegedPorts, chrootDevices = settings.chrootDevices)
                val modes = when (requested) {
                    RuntimeMode.Auto -> if (rootConfirmed) listOf(RuntimeMode.Chroot, RuntimeMode.PRoot) else listOf(RuntimeMode.PRoot)
                    else -> listOf(requested)
                }
                for (mode in modes) {
                    if (!state.value.running) break
                    systemBus?.rootAvailable = false
                    diagnostic(launcherCheck(distribution, mode))
                    desktop?.deviceFailure?.let {
                        launchIssue("desktop-device", tr(R.string.workspace_check_desktop_devices), it)
                    }
                    val sample = if (mode.rootless && syncStats)
                        runCatching(access::procSnapshot).getOrDefault(emptyMap()) else emptyMap()
                    var procError: String? = null
                    val proc = if (sample.isEmpty()) null else runCatching {
                        val directory = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "ws-proc-").toFile()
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
                        val args = desktop?.command(mode, softwareFallback = needsSoftware, rootlessUid = account?.uid ?: 0) ?: command
                        engines.getValue(mode).start(request.copy(procSnapshot = proc, command = args)).start()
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
                            if (!state.value.running) current.close()
                            if (proc != null) updater = scope.launch(Dispatchers.IO) {
                                var previous = sample
                                while (true) {
                                    delay(750)
                                    val current = runCatching(access::procSnapshot).getOrDefault(emptyMap())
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
                                output.bufferedReader().useLines { lines -> lines.forEach(::append) }
                            } else {
                                val changed = Channel<Unit>(Channel.CONFLATED)
                                val pending = StringBuilder()
                                fun publishTranscript() = synchronized(pending) {
                                    if (pending.isNotEmpty()) {
                                        val text = pending.toString()
                                        pending.setLength(0)
                                        state.update { it.copy(logs = (it.logs + text).takeLast(WorkspaceStore.logLimit)) }
                                    }
                                }
                                val publisher = launch(Dispatchers.Default) {
                                    for (ignored in changed) {
                                        delay(125)
                                        publishTranscript()
                                    }
                                }
                                val bytes = object : java.io.FilterInputStream(output) {
                                    override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
                                        val count = super.read(buffer, offset, size)
                                        if (count > 0) terminal.feed(buffer, count, offset)
                                        return count
                                    }
                                }
                                try {
                                    bytes.reader().use { reader ->
                                        val chunk = CharArray(4096)
                                        while (true) {
                                            val count = reader.read(chunk)
                                            if (count < 0) break
                                            synchronized(pending) {
                                                pending.append(chunk, 0, count)
                                                val excess = pending.length - WorkspaceStore.logLimit
                                                if (excess > 0) pending.delete(0, excess)
                                            }
                                            changed.trySend(Unit)
                                        }
                                    }
                                } finally {
                                    publisher.cancel()
                                    changed.close()
                                    publishTranscript()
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
                    if (!process.isAlive || process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                        val code = process.waitFor()
                        exitCode = code
                        val detail = tr(R.string.text_1_exited_with_status_2, mode.label, code)
                        if (!initialized && state.value.running)
                            launchIssue("attempt-${mode.name}", mode.label, detail)
                        else diagnostic(ReadinessCheck("result", tr(R.string.workspace_check_session_result),
                            if (state.value.running) code == 0 else null, detail))
                        if (initialized || code == 0 || !state.value.running) break
                    } else break
                }
            } catch (error: Exception) {
                if (state.value.running) launchIssue("result", tr(R.string.workspace_check_session_result),
                    error.localizedMessage ?: tr(R.string.text_launch_failed))
            }
            finally {
                systemBus?.close()
                terminal?.finish()
                archive(SessionLogEntry(startedAt, distribution.name, state.value.logs, distribution.id))
                if (state.getAndUpdate { it.copy(running = false) }.running && exitCode != 0)
                    message(exitCode?.let { tr(R.string.text_session_exited_with_status_1_see_log, it) }
                        ?: tr(R.string.text_unable_to_start_see_log))
            }
        }
    }

    fun stop() {
        state.update { it.copy(running = false) }
        handle?.close()
    }

    fun append(line: String) = state.update { it.copy(logs = (it.logs + line + "\n").takeLast(WorkspaceStore.logLimit)) }
    fun message(value: String?) {
        if (!value.isNullOrBlank()) noticeQueue.trySend(value)
    }

    override fun close() {
        stop()
        scope.cancel()
        noticeQueue.close()
        terminalInput.close()
        state.value.terminal?.close()
        state.value.rootfs.installTerminal?.close()
        usb.close()
        access.close()
    }
}
