package com.w57736e.walden

import android.content.Context
import android.net.Uri
import com.w57736e.walden.preset.CatalogConfig
import com.w57736e.walden.preset.ConfigAssets
import com.w57736e.walden.preset.ConfigBundle
import com.w57736e.walden.preset.ConfigCatalog
import com.w57736e.walden.preset.PreparedConfig
import com.w57736e.walden.bridge.ShizukuAccess
import com.w57736e.walden.bridge.SystemBusBridge
import com.w57736e.walden.bridge.UsbAccess
import com.w57736e.walden.preset.GuestPreset
import com.w57736e.walden.preset.GuestConfiguration
import com.w57736e.walden.preset.GuestAction
import com.w57736e.walden.preset.GuestCommand
import com.w57736e.walden.preset.GuestActionKind
import com.w57736e.walden.preset.PresetInstaller
import com.w57736e.walden.preset.RuntimePackages
import com.w57736e.walden.driver.DriverDevice
import com.w57736e.walden.driver.DriverLibrary
import com.w57736e.walden.driver.MesaDepot
import com.w57736e.walden.driver.MesaInstall
import com.w57736e.walden.driver.MesaRelease
import com.w57736e.walden.driver.MesaSource
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.model.DesktopOverlayMemory
import com.w57736e.walden.model.defaultGuestUsername
import com.w57736e.walden.model.GuestArchitecture
import com.w57736e.walden.model.Appearance
import com.w57736e.walden.font.FontDepot
import com.w57736e.walden.font.NerdFont
import com.w57736e.walden.appearance.OnlinePalette
import com.w57736e.walden.appearance.OnlinePaletteDepot
import com.w57736e.walden.font.WorkspaceFont
import com.w57736e.walden.model.ProbePreset
import com.w57736e.walden.model.RuntimeMode
import com.w57736e.walden.model.Settings
import com.w57736e.walden.runtime.ChrootEngine
import com.w57736e.walden.runtime.DesktopSession
import com.w57736e.walden.runtime.GuestReadiness
import com.w57736e.walden.runtime.GuestLaunch
import com.w57736e.walden.runtime.GuestSessionRunner
import com.w57736e.walden.runtime.GuestOutput
import com.w57736e.walden.runtime.LaunchReadiness
import com.w57736e.walden.runtime.ReadinessCheck
import com.w57736e.walden.runtime.ReadinessReport
import com.w57736e.walden.runtime.PRootBinaries
import com.w57736e.walden.runtime.PRootBinaryState
import com.w57736e.walden.runtime.PRootSource
import com.w57736e.walden.runtime.QemuBinaries
import com.w57736e.walden.runtime.QemuState
import com.w57736e.walden.runtime.RootlessEngine
import com.w57736e.walden.runtime.SessionRequest
import com.w57736e.walden.runtime.chrootCheck
import com.w57736e.walden.runtime.systemBusCheck
import com.w57736e.walden.store.WorkspaceStore
import com.w57736e.walden.store.SessionLogEntry
import com.w57736e.walden.store.SessionLogStore
import com.w57736e.walden.runtime.SessionTranscript
import com.w57736e.walden.store.InstallCheckpoint
import com.w57736e.walden.store.InstallStep
import com.w57736e.walden.store.RootfsInstall
import com.w57736e.walden.store.RootfsImage
import com.w57736e.walden.store.RootfsDepot
import com.w57736e.walden.store.RootfsRelease
import com.w57736e.walden.store.RootfsProvisioner
import com.w57736e.walden.store.RootfsSource
import com.w57736e.walden.terminal.TerminalBuffer
import com.w57736e.walden.update.AppUpdates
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
import com.w57736e.walden.display.OutputScaleRules
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.w57736e.walden.launcher.CatalogFiles
import com.w57736e.walden.launcher.LauncherCatalog
import com.w57736e.walden.launcher.scanDesktopApps
import com.w57736e.walden.model.DisplayPath
import com.w57736e.walden.launcher.AppGuest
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
    private val scaleDetection = Mutex()
    private val scaleRules by lazy { context.assets.open("display/output-scale.xml").bufferedReader().use { OutputScaleRules(it.readText()) } }
    private val transcript = SessionTranscript(scope, SessionLogStore.logLimit)
    val liveLog get() = transcript.text
    val startupLog get() = transcript
    fun logSnapshot() = transcript.snapshot()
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
    private val configAssets = ConfigAssets(File(context.filesDir, "config-assets"))
    private val configCatalog = ConfigCatalog()
    private val installer = PresetInstaller(context, configAssets)
    private val rootfsProvisioner = RootfsProvisioner(context, store, rootfsDepot, installer, engines, chroot::requireSuperuser)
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
    val state = MutableStateFlow(WorkspaceState())
    private val access = ShizukuAccess(context) { value, authorized ->
        state.update { it.copy(shizuku = value, shizukuAuthorized = authorized) }
    }
    val usb = UsbAccess(context)
    private fun runner(scope: CoroutineScope, transcript: SessionTranscript) = GuestSessionRunner(scope, context.cacheDir, engines, store::rootfs,
        { distribution, username -> store.sessionAccount(distribution, username) },
        ::createSystemBus, access::procSnapshot, { distribution, mode ->
            launcherCheck(distribution, mode)
        }, ::cpuCheck, transcript)
    private val sessionRunner = runner(scope, transcript)
    private val appContainers = mutableMapOf<String, Int>()

    fun reserveApp(containerId: String) {
        check(!state.value.importing && !state.value.drivers.removing &&
            state.value.rootfs.install?.targetId != containerId) { tr(R.string.launcher_container_busy) }
        appContainers[containerId] = appContainers.getOrDefault(containerId, 0) + 1
    }

    fun releaseApp(containerId: String) {
        val count = appContainers[containerId] ?: return
        if (count == 1) appContainers.remove(containerId) else appContainers[containerId] = count - 1
    }

    private var rootConfirmed: Boolean
        get() = sessionRunner.rootConfirmed
        set(value) { sessionRunner.rootConfirmed = value }
    private val noticeQueue = Channel<String>(Channel.BUFFERED)
    val notices = noticeQueue.receiveAsFlow()
    val appUpdates = AppUpdates(context, scope, ::message)
    val driverLibrary = DriverLibrary(context, scope, depot, store.preferences,
        readState = { state.value.drivers },
        updateState = { change -> state.update { it.copy(drivers = change(it.drivers)) } },
        canRemove = { !state.value.running && !state.value.importing && appContainers.isEmpty() },
        settingsChanged = ::reloadSettings, message = ::message)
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

    private fun updatePRootBinaries(operation: () -> com.w57736e.walden.runtime.PRootRelease?) {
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

    suspend fun catalogConfigs(): List<CatalogConfig> = runInterruptible(Dispatchers.IO) { configCatalog.list() }

    suspend fun catalogConfig(entry: CatalogConfig): PreparedConfig =
        runInterruptible(Dispatchers.IO) { configCatalog.prepare(entry) }

    suspend fun readConfigBundle(uri: Uri): PreparedConfig = runInterruptible(Dispatchers.IO) {
        requireNotNull(context.contentResolver.openInputStream(uri)).use(ConfigBundle::read)
    }

    fun installConfig(config: PreparedConfig, archive: Uri?, runtime: RuntimeMode, username: String,
        installRuntimePackages: Boolean,
    ): Boolean {
        if (!canStartRootfsWork() || state.value.rootfs.install != null) return false
        val manifest = config.manifest
        val release = manifest.configuration.recipe?.rootfs
        if (archive == null && release == null) return false
        state.update { it.copy(importing = true) }
        scope.launch {
            val plan = try {
                runInterruptible(Dispatchers.IO) {
                    val image = if (archive != null) {
                        requireNotNull(context.contentResolver.openInputStream(archive)).use(store.images::capture).also {
                            require(release == null || release.digest == it.digest) { tr(R.string.config_archive_mismatch) }
                        }
                    } else RootfsImage.from(checkNotNull(release))
                    RootfsInstall(manifest.name, image, configAssets.store(config), runtime,
                        expectedDistro = release?.distroId, guestUsername = username,
                        installRuntimePackages = installRuntimePackages)
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                message(error.localizedMessage ?: tr(R.string.container_config_invalid))
                null
            } finally {
                state.update { it.copy(importing = false) }
            }
            if (plan != null) installRootfs(plan)
        }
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
                    rootfsProvisioner.install(plan, output, ::stage,
                        { progress -> state.update { it.copy(rootfs = it.rootfs.copy(progress = progress)) } },
                        ::record, onChrootReady = { rootConfirmed = true })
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
            val settings = store.preferences.settings(installed)
            if (settings.guestUsername.ifEmpty { defaultGuestUsername } != installed.guestUsername) {
                store.preferences.save(settings.copy(guestUsername = installed.guestUsername), installed)
            }
        }
        if (plan.targetId == null || before?.id == plan.targetId) store.select(installed)
        val distributions = store.distributions()
        val selected = store.selected(distributions)
        store.forgetRootfs(plan)
        val output = state.value.rootfs.installTerminal
        state.update { it.copy(distributions = distributions, selected = selected, settings = store.preferences.settings(selected),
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


    init {
        scope.launch { state.map { it.selected?.takeIf { row -> row.importedImage && row.detectedScale == null }?.id }.distinctUntilChanged().collect { id ->
            state.value.distributions.firstOrNull { it.id == id }?.let { detectScale(it) }
        } }
        scope.launch { state.map { it.settings.devices }.distinctUntilChanged().collect(usb::configure) }
        runCatching {
            val distributions = store.distributions()
            val selected = store.selected(distributions)
            val installedDrivers = depot.installed()
            val defaultDriver = store.preferences.settings().mesaPackage
            installedDrivers.firstOrNull { it.distributionSpecific && it.id == defaultDriver }?.let { legacy ->
                store.preferences.scopeCachedDriver(legacy.id, distributions.filter(legacy::supports))
            }
            val defaults = store.preferences.settings()
            val checkpoint = runCatching { store.pendingRootfs() }.getOrNull()
            transcript.reset(store.sessionLogs.lastLog())
            state.value = WorkspaceState(store.preferences.settings(selected), distributions, selected, shizuku = state.value.shizuku,
                shizukuAuthorized = state.value.shizukuAuthorized,
                drivers = DriverState(installed = installedDrivers), defaults = defaults,
                logHistory = store.sessionLogs.logs(), appearance = store.appearance(), fonts = fonts.installed(),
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
        runCatching { store.preferences.settings(distribution).also { store.select(distribution) } }
            .onSuccess { settings -> state.update { it.copy(selected = distribution, settings = settings) } }
            .onFailure { message(it.localizedMessage) }
    }
    fun shizuku() = access.connect()

    fun installDriverRuntimePackages(distribution: Distribution) {
        if (!canStartRootfsWork() || state.value.rootfs.install != null ||
            RuntimePackages.forDistribution(distribution.release?.id) == null) return
        driverLibrary.perform(tr(R.string.workspace_install_runtime_packages)) {
            state.update { it.copy(importing = true) }
            val output = newInstallTerminal()
            val log = StringBuilder()
            try {
                runInterruptible(Dispatchers.IO) {
                    val preferred = distribution.runtime(store.preferences.settings(distribution).runtime)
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
        transcript.reset()
    }

    fun completeDisplayProbe(started: Long, result: String) {
        append(result)
        val entry = SessionLogEntry(started, tr(R.string.text_display_probe), transcript.snapshot())
        scope.launch(Dispatchers.IO) { archive(entry) }
    }

    private fun archive(entry: SessionLogEntry) {
        runCatching { store.sessionLogs.saveLog(entry) }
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

    fun settingsFor(distribution: Distribution) = store.preferences.settings(distribution)

    fun hasOverrides(distribution: Distribution) = store.preferences.hasOverrides(distribution)

    fun save(settings: Settings, announce: Boolean = true, distribution: Distribution? = null) {
        runCatching { store.preferences.save(settings, distribution) }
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
            state.update { it.copy(distributions = entries, selected = selected, settings = store.preferences.settings(selected),
                settingsRevision = it.settingsRevision + 1, readiness = null) }
        }.onFailure { message(it.localizedMessage ?: tr(R.string.container_config_invalid)) }.isSuccess
    }

    fun resetContainerSettings(distribution: Distribution) {
        runCatching { store.preferences.reset(distribution) }.onSuccess { reloadSettings() }.onFailure { message(it.localizedMessage) }
    }

    private fun reloadSettings() {
        state.update { current ->
            current.copy(settings = store.preferences.settings(current.selected), defaults = store.preferences.settings(),
                settingsRevision = current.settingsRevision + 1)
        }
    }

    fun importRootfs(uri: Uri, name: String, username: String, installRuntimePackages: Boolean) {
        if (!canStartRootfsWork() || state.value.rootfs.install != null) return
        captureRootfs(uri) { image -> RootfsInstall(name, image, guestUsername = username, importedImage = true,
            installRuntimePackages = installRuntimePackages) }
    }

    fun deleteContainer(distribution: Distribution) {
        if (distribution.id in appContainers) return message(tr(R.string.launcher_container_busy))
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
                state.update { it.copy(distributions = entries, selected = selected, settings = store.preferences.settings(selected),
                    importing = false, readiness = null, desktopResult = it.desktopResult?.takeUnless { result ->
                        result.first == distribution.id
                    }) }
            }
        }
    }

    fun resetContainer(distribution: Distribution, archive: Uri? = null) {
        if (distribution.id in appContainers) return message(tr(R.string.launcher_container_busy))
        if (!canStartRootfsWork() || state.value.rootfs.install != null || distribution.external != null) return
        val current = state.value.distributions.firstOrNull { it.id == distribution.id } ?: return
        fun resetPlan(image: RootfsImage) = RootfsInstall(current.name, image, current.configuration, current.runtimePin,
            targetId = current.id, retiredStorageId = current.storageId, importedImage = current.importedImage,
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
                val settings = store.preferences.settings(entry)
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

    private fun catalog(distribution: Distribution) = CatalogFiles(distribution.external?.let(chroot::catalog) ?: ProcessBuilder(
        File(context.applicationInfo.nativeLibraryDir, "libwalden_catalog.so").path, store.rootfs(distribution).path))

    private fun desktopHome(distribution: Distribution, settings: Settings) = distribution.external?.home
        ?: store.sessionAccount(distribution, settings.guestUsername, prepare = false)?.home ?: "/root"

    suspend fun detectScale(distribution: Distribution): Int = scaleDetection.withLock {
        val current = state.value.distributions.firstOrNull { it.id == distribution.id } ?: return@withLock 100
        current.detectedScale?.let { return@withLock it }
        if (!current.importedImage) return@withLock 100
        val settings = store.preferences.settings(current)
        val launch = current.configuration.launch.orderedActions.firstOrNull { it.kind == GuestActionKind.Wayland }?.command
        val scale = try {
            runInterruptible(Dispatchers.IO) {
                catalog(current).use { files ->
                    scaleRules.detect(desktopHome(current, settings), launch?.environment.orEmpty() + settings.guestEnvironment,
                        launch?.argv.orEmpty(), { files.read(it)?.decodeToString() }, files::list)
                } ?: 100
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return@withLock 100
        }
        rememberOutputScale(current, scale)
        scale
    }

    private suspend fun rememberOutputScale(current: Distribution, scale: Int) {
        withContext(Dispatchers.IO) { store.recordScale(current, scale) }
        fun Distribution.updated() = if (id == current.id && storageId == current.storageId) copy(detectedScale = scale) else this
        state.update { value -> value.copy(selected = value.selected?.updated(), distributions = value.distributions.map { it.updated() }) }
    }

    suspend fun desktopApps(distribution: Distribution, onlyId: String? = null): LauncherCatalog = runInterruptible(Dispatchers.IO) {
        val settings = store.preferences.settings(distribution)
        catalog(distribution).use { scanDesktopApps(it, desktopHome(distribution, settings), settings.guestEnvironment,
            context.resources.configuration.locales[0], onlyId) }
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
            val driver = if (preset == null) desktopDriver(settings, distribution) else null
            DesktopSession(context, preset?.applyTo(settings) ?: settings, distribution, preset, driver, rootConfirmed, action) {
                mediaForeground
            }
        }
            .onFailure { message(it.localizedMessage) }.getOrNull()
    }

    private fun desktopDriver(settings: Settings, distribution: Distribution) =
        settings.mesaPackage.takeIf { it.isNotEmpty() }?.let { id ->
            val installed = requireNotNull(depot.find(id)) { tr(R.string.text_cached_mesa_driver_is_unavailable_download_it_again_or_choose_a_g) }
            installed.takeIf { it.supports(distribution) && state.value.drivers.device?.let(it::accepts) != false }
                .also { if (it == null) message(tr(R.string.driver_guest_incompatible)) }
        }

    suspend fun prepareApp(containerId: String, actionId: String, desktopId: String, withMangoHud: Boolean, scope: CoroutineScope, log: SessionTranscript,
                           foreground: () -> Boolean): AppGuest {
        val distribution = state.value.distributions.firstOrNull { it.id == containerId }
        val action = distribution?.configuration?.launch?.actions?.firstOrNull {
            it.id == actionId && it.kind == GuestActionKind.Launcher
        }
        require(distribution != null && action != null) { tr(R.string.launcher_app_missing) }
        val catalog = desktopApps(distribution, desktopId)
        val app = catalog.apps.singleOrNull()?.takeUnless { it.entry.terminal } ?: error(tr(R.string.launcher_app_missing))
        val settings = store.preferences.settings(distribution).copy(display = DisplayPath.DirectSurface)
        val runner = runner(scope, log).also { it.rootConfirmed = rootConfirmed }
        val resolved = distribution.copy(detectedScale = distribution.detectedScale ?: detectScale(distribution))
        val desktop = DesktopSession(context, settings, resolved, driver = desktopDriver(settings, distribution),
            rootConfirmed = rootConfirmed, action = action.copy(command = catalog.command(app, withMangoHud)), foreground = foreground)
        val plan = GuestLaunch(distribution, settings, distribution.runtime(settings.runtime), desktop, false, null, emptyList())
        return AppGuest(app, desktop, runner, plan, log)
    }

    fun archiveApp(guest: AppGuest, started: Long) = archive(SessionLogEntry(started,
        guest.app.entry.name, guest.log.snapshot(), guest.desktop.containerId))

    fun startDesktop(desktop: DesktopSession) = start(desktop = desktop)

    fun start(desktop: DesktopSession? = null, admin: Boolean = false, action: GuestAction? = null,
              launcherCommand: GuestCommand? = null): Boolean {
        val distribution = state.value.selected ?: return false
        if (session?.isActive == true || state.value.importing) return false
        if (desktop == null && action == null &&
            ((admin && !distribution.configuration.launch.showAdminShell) ||
                (!admin && !distribution.canOpenUserShell))) return false
        val kind = if (launcherCommand == null) GuestActionKind.Terminal else GuestActionKind.Launcher
        if (launcherCommand != null && (action == null || admin || desktop != null)) return false
        if (action != null && (action.kind != kind || action !in distribution.configuration.launch.actions)) return false
        val terminalCommand = launcherCommand ?: action?.command.takeIf { !admin && desktop == null }
        val command = if (terminalCommand == null) listOf("/bin/sh", "-i") else {
            listOf("/usr/bin/env") + terminalCommand.environment.map { (key, value) -> "$key=$value" } + terminalCommand.argv
        }
        val requested = distribution.runtime(desktop?.settings?.runtime ?: state.value.settings.runtime)
        val settings = desktop?.settings ?: state.value.settings
        val terminal = if (desktop == null) sessionRunner.terminal() else null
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
        val previous = state.value.terminal
        readinessJob?.cancel()
        transcript.reset()
        state.update { it.copy(running = true, terminal = terminal,
            desktopResult = if (desktop != null) null else it.desktopResult,
            lastLaunch = LaunchReadiness(distribution.id, startedAt)) }
        previous?.close()
        val plan = GuestLaunch(distribution, settings, requested, desktop, admin, terminalCommand, command)
        session = scope.launch(Dispatchers.IO) {
            var exitCode: Int? = null
            try {
                kotlinx.coroutines.coroutineScope {
                    val monitor = desktop?.takeIf { it.observeOutput }?.let {
                        launch {
                            com.w57736e.walden.display.observeGuestOutput(it.socket,
                                File(context.applicationInfo.nativeLibraryDir, "libwalden_output_scale.so"), it::guestRuntimeDirectory,
                                { if (it.activeRuntime == RuntimeMode.Chroot) chroot.requireSuperuser() else null }) { scale ->
                                scaleDetection.withLock {
                                    if (state.value.distributions.any { row -> row.id == distribution.id && row.detectedScale != scale })
                                        rememberOutputScale(distribution, scale)
                                }
                            }
                        }
                    }
                    try { exitCode = sessionRunner.run(plan, terminal, { state.value.running }, ::diagnostic) }
                    finally { monitor?.cancel() }
                }
            } finally {
                terminal?.finish()
                archive(SessionLogEntry(startedAt, distribution.name, transcript.snapshot(), distribution.id))
                if (state.getAndUpdate { it.copy(running = false) }.running && exitCode != 0)
                    message(exitCode?.let { tr(R.string.text_session_exited_with_status_1_see_log, it) }
                        ?: tr(R.string.text_unable_to_start_see_log))
            }
        }
        return true
    }

    fun stop() {
        state.update { it.copy(running = false) }
        sessionRunner.stop()
    }

    fun append(line: String) = transcript.appendLine(line)
    fun message(value: String?) {
        if (!value.isNullOrBlank()) noticeQueue.trySend(value)
    }

    override fun close() {
        stop()
        scope.cancel()
        noticeQueue.close()
        sessionRunner.close()
        state.value.terminal?.close()
        state.value.rootfs.installTerminal?.close()
        usb.close()
        access.close()
    }
}
