package local.workspace.ui

import local.workspace.R
import local.workspace.tr

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.display.GraphicsProbe
import local.workspace.display.DesktopOutput
import local.workspace.display.DesktopInputPort
import local.workspace.display.desktopGeometry
import local.workspace.display.dimensionLabel
import local.workspace.model.DesktopBackAction
import local.workspace.model.Distribution
import local.workspace.model.RuntimeMode
import local.workspace.model.ToolbarEdge
import local.workspace.preset.GuestAction
import local.workspace.preset.GuestActionKind
import local.workspace.runtime.DesktopSession
import local.workspace.terminal.TerminalHistory
import local.workspace.terminal.TerminalPane

private enum class Page(private val caption: () -> String, val icon: ImageVector) {
    Home({ tr(R.string.text_workspace) }, Icons.Default.Home), Containers({ tr(R.string.text_containers) }, Icons.AutoMirrored.Filled.List),
    Settings({ tr(R.string.text_settings) }, Icons.Default.Settings), Debug({ tr(R.string.text_debug) }, Icons.Default.Build);
    val label get() = caption()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceScreen(state: WorkspaceState, controller: WorkspaceController) {
    var page by rememberSaveable { mutableStateOf(Page.Home) }
    var graphics by rememberSaveable { mutableStateOf(false) }
    var section by rememberSaveable { mutableStateOf<SettingSection?>(null) }
    var settingDetail by rememberSaveable { mutableStateOf<SettingDetail?>(null) }
    var configuredContainer by rememberSaveable { mutableStateOf<String?>(null) }
    var graphicsPreset by rememberSaveable { mutableStateOf<Int?>(null) }
    var graphicsStarted by rememberSaveable { mutableStateOf(0L) }
    var desktop by remember { mutableStateOf<DesktopSession?>(null) }
    if (desktop != null) {
        val current = checkNotNull(desktop)
        val close = { controller.stop(); desktop = null }
        val input = remember(current) { DesktopInputPort() }
        val options = current.settings.desktop
        var extraKeys by remember(current) { mutableStateOf(options.toolbarInitiallyVisible) }
        val toggleKeys = { if (options.toolbarEnabled) extraKeys = !extraKeys }
        var started by remember(current) { mutableStateOf(false) }
        var firstFrame by remember(current) { mutableStateOf(false) }
        var frameTimeout by remember(current) { mutableStateOf(false) }
        LaunchedEffect(started, firstFrame) {
            if (started && !firstFrame) {
                kotlinx.coroutines.delay(15000)
                frameTimeout = true
                controller.reportDesktop(false)
            }
        }
        val activity = LocalContext.current as? ComponentActivity
        val dimensions = desktopGeometry(current.settings).resolve(current.settings)
        var inPictureInPicture by remember(activity) { mutableStateOf(activity?.isInPictureInPictureMode == true) }
        DisposableEffect(activity, current, dimensions) {
            val listener = androidx.core.util.Consumer<androidx.core.app.PictureInPictureModeChangedInfo> {
                inPictureInPicture = it.isInPictureInPictureMode
            }
            activity?.addOnPictureInPictureModeChangedListener(listener)
            val supported = activity?.packageManager?.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) == true
            if (supported && options.pictureInPicture) {
                val ratio = Rational(dimensions.first, dimensions.second)
                activity?.setPictureInPictureParams(PictureInPictureParams.Builder()
                    .setAspectRatio(if (ratio.toFloat() in .42f..2.38f) ratio else Rational(16, 9))
                    .setAutoEnterEnabled(true).build())
            }
            onDispose {
                activity?.removeOnPictureInPictureModeChangedListener(listener)
                if (supported && options.pictureInPicture)
                    activity?.setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(false).build())
            }
        }
        LaunchedEffect(started, state.running) {
            if (started && !state.running) desktop = null
        }
        androidx.compose.runtime.DisposableEffect(current) {
            onDispose {
                controller.stop()
                runCatching { current.close() }
            }
        }
        var lastBack by remember(current) { mutableStateOf<Long?>(null) }
        DesktopBackHandler(activity) {
            val now = SystemClock.uptimeMillis()
            if (lastBack?.let { now - it <= options.doubleBackMillis } == true) {
                page = Page.Home
                section = null
                settingDetail = null
                configuredContainer = null
                close()
            } else {
                lastBack = now
                input.releaseCapture?.invoke()
                when (options.backAction) {
                    DesktopBackAction.Backspace -> input.tap(14)
                    DesktopBackAction.Escape -> input.tap(1)
                    DesktopBackAction.Keyboard -> input.toggleIme?.invoke(false)
                    DesktopBackAction.Ignore -> Unit
                }
            }
        }
        Box(Modifier.fillMaxSize()) {
            DesktopOutput(current, input, toggleKeys, onReady = {
                controller.startDesktop(current)
                started = true
            }, onFirstFrame = {
                firstFrame = true
                controller.reportDesktop(true)
            }) {
                if (started && !firstFrame && !frameTimeout) controller.reportDesktop(false)
                controller.append(it)
                if (!started) controller.message(it)
                desktop = null
            }
            if (!firstFrame && current.settings.display != local.workspace.model.DisplayPath.Headless) {
                Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!frameTimeout) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(tr(if (frameTimeout) R.string.workspace_frame_missing else R.string.workspace_frame_wait))
                    }
                }
            }
            if (!inPictureInPicture) DesktopControls(extraKeys, toggleKeys.takeIf { options.toolbarEnabled }, { input.toggleIme?.invoke(true) },
                close, Modifier.align(Alignment.TopEnd).padding(14.dp))
            if (extraKeys && options.toolbarEnabled && !inPictureInPicture) {
                val position = when (options.toolbarEdge) {
                    ToolbarEdge.Top -> Alignment.TopCenter
                    ToolbarEdge.Bottom -> Alignment.BottomCenter
                    ToolbarEdge.Left -> Alignment.CenterStart
                    ToolbarEdge.Right -> Alignment.CenterEnd
                }
                ExtraKeys(input, options.toolbarEdge, options.toolbarOpacity / 100f,
                    Modifier.align(position).padding(14.dp))
            }
        }
        return
    }
    if (graphics) {
        fun closeProbe(result: String) {
            if (!graphics) return
            graphics = false
            controller.completeDisplayProbe(graphicsStarted, result)
        }
        val backPreview = workspaceBackPreview { closeProbe(tr(R.string.text_stop_display_probe)) }
        Box(Modifier.fillMaxSize().then(backPreview)) {
            GraphicsProbe(controller.probeConfiguration(graphicsPreset), controller::append) {
                controller.message(it)
                closeProbe(it)
            }
            TextButton(onClick = { closeProbe(tr(R.string.text_stop_display_probe)) }, Modifier.align(Alignment.TopEnd).padding(36.dp)) {
                Text(tr(R.string.text_stop_display_probe))
            }
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val notices = remember { SnackbarHostState() }
        LaunchedEffect(controller, notices) {
            controller.notices.collect { message ->
                notices.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Short)
            }
        }
        val expanded = maxWidth >= 840.dp
        val settingsTwoPane = maxWidth >= if (expanded) 930.dp else 822.dp
        val distribution = if (page == Page.Containers)
            state.distributions.firstOrNull { it.id == configuredContainer } else null
        val settingsOpen = page == Page.Settings || distribution != null
        val showSectionBack = settingsOpen && section != null && !settingsTwoPane
        val showBack = settingsOpen && (settingDetail != null || showSectionBack || distribution != null)
        fun back() {
            notices.currentSnackbarData?.dismiss()
            when {
                settingDetail != null -> settingDetail = null
                showSectionBack -> section = null
                distribution != null -> {
                    configuredContainer = null
                    section = null
                }
                else -> page = Page.Home
            }
        }
        fun navigate(destination: Page) {
            notices.currentSnackbarData?.dismiss()
            if (page != destination || destination == Page.Containers) {
                section = null
                settingDetail = null
                configuredContainer = null
            }
            page = destination
        }
        val backPreview = workspaceBackPreview(enabled = page != Page.Home, onBack = ::back)
        Scaffold(
            modifier = backPreview,
            snackbarHost = { SnackbarHost(notices) },
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!showBack) Image(painterResource(R.drawable.workspace_mark), null, Modifier.size(32.dp))
                            Text(tr(R.string.workspace_app_name), style = MaterialTheme.typography.titleLarge)
                        }
                    },
                    navigationIcon = {
                        if (showBack) IconButton(onClick = ::back) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, tr(R.string.text_back))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            },
            bottomBar = {
                if (!expanded) NavigationBar {
                    Page.entries.forEach { item ->
                        NavigationBarItem(page == item, { navigate(item) }, { Icon(item.icon, null) },
                            label = { Text(item.label) })
                    }
                }
            },
        ) { inset ->
            Row(Modifier.fillMaxSize().padding(inset)) {
                if (expanded) NavigationRail(Modifier.fillMaxHeight()) {
                    Page.entries.forEach { item ->
                        NavigationRailItem(page == item, { navigate(item) }, { Icon(item.icon, null) },
                            label = { Text(item.label) })
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                    if (settingsOpen) {
                        SettingsWorkspace(state, controller, distribution, section, settingDetail, settingsTwoPane,
                            onSection = { section = it; settingDetail = null },
                            onDetail = { settingDetail = it })
                    } else key(page) {
                        LazyColumn(
                            Modifier.widthIn(max = if (page == Page.Home) 1130.dp else 960.dp).fillMaxWidth(),
                            state = rememberLazyListState(),
                            contentPadding = PaddingValues(horizontal = if (expanded) 30.dp else 16.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            item { Text(page.label, style = MaterialTheme.typography.headlineLarge) }
                            item {
                                when (page) {
                                    Page.Home -> Home(state, controller, { navigate(Page.Containers) }, { action ->
                                        desktop = controller.prepareDesktop(action = action)
                                    }) { destination ->
                                        navigate(Page.Settings)
                                        section = destination
                                    }
                                    Page.Containers -> Containers(state, controller) {
                                        configuredContainer = it.id
                                        section = null
                                        settingDetail = null
                                    }
                                    Page.Debug -> Debug(state, controller, { index ->
                                        graphicsPreset = index
                                        graphicsStarted = System.currentTimeMillis()
                                        controller.beginDisplayProbe()
                                        graphics = true
                                    }) { index -> desktop = controller.prepareDesktop(index) }
                                    Page.Settings -> Unit
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopControls(expanded: Boolean, toggle: (() -> Unit)?, keyboard: () -> Unit, close: () -> Unit,
    modifier: Modifier) {
    Surface(modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(19.dp)) {
        Row(Modifier.padding(horizontal = 6.dp)) {
            if (toggle != null) TextButton(onClick = toggle) { Text(if (expanded) tr(R.string.text_hide_extra_keys) else tr(R.string.text_extra_keys)) }
            val imeLabel = tr(R.string.workspace_soft_keyboard)
            IconButton(onClick = keyboard, modifier = Modifier.semantics { contentDescription = imeLabel }) {
                Box(Modifier.size(22.dp)) {
                    SettingGlyph(SettingSection.Input, Modifier.fillMaxSize())
                }
            }
            TextButton(onClick = close) { Text(tr(R.string.text_end_desktop)) }
        }
    }
}

@Composable
private fun ExtraKeys(input: DesktopInputPort, edge: ToolbarEdge, opacity: Float, modifier: Modifier) {
    val keys: @Composable () -> Unit = {
        val keys = listOf("Esc" to 1, "Tab" to 15, "Super" to 125, "←" to 105, "↑" to 103,
            "↓" to 108, "→" to 106, "Enter" to 28)
        for ((label, code) in keys) TextButton(onClick = { input.tap(code) }) { Text(label) }
        TextButton(onClick = { input.tap(29, 46) }) { Text("Ctrl+C") }
    }
    Surface(modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = opacity),
        shape = RoundedCornerShape(19.dp)) {
        if (edge == ToolbarEdge.Left || edge == ToolbarEdge.Right) Column(content = { keys() })
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp), content = { keys() })
    }
}

@Composable
private fun Home(state: WorkspaceState, controller: WorkspaceController, onContainers: () -> Unit, onDesktop: (GuestAction?) -> Unit,
    onSettings: (SettingSection) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        LaunchedEffect(state.selected?.id, state.settingsRevision, state.running, state.importing) {
            if (!state.running && !state.importing) controller.refreshReadiness()
        }
        WorkspaceHero(state.selected?.name ?: tr(R.string.text_run_linux),
            graphic = { SettingGlyph(SettingSection.Linux, Modifier.size(44.dp)) }) {
            if (state.selected == null) {
                Button(onClick = onContainers) { Text(tr(R.string.text_open_containers)) }
            } else if (state.running) {
                FilledTonalButton(onClick = controller::stop) { Text(tr(R.string.text_stop_session)) }
            } else {
                val report = state.readiness?.takeIf { it.distributionId == state.selected.id }
                var details by rememberSaveable(state.selected.id) { mutableStateOf(false) }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (report?.checking == true) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Icon(if (report?.ready == true) Icons.Default.Check else Icons.Default.Info,
                        contentDescription = null, modifier = Modifier.size(18.dp))
                    val status = when {
                        report == null || report.checking -> R.string.workspace_checking
                        report.authorization -> R.string.workspace_check_authorize
                        report.ready -> R.string.text_ready
                        else -> R.string.workspace_check_attention
                    }
                    Text(tr(status), style = MaterialTheme.typography.labelLarge)
                    if (report != null) Text(report.mode.label, style = MaterialTheme.typography.labelMedium)
                    IconButton(onClick = { details = !details }) {
                        Icon(Icons.Default.Info, tr(R.string.workspace_check_details))
                    }
                }
                if (details || report?.authorization == true) {
                    report?.checks.orEmpty().forEach { check ->
                        Text(if (check.passed) "${check.label}  ✓" else "${check.label}  ·  ${tr(R.string.workspace_check_failed)}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    report?.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    state.desktopResult?.takeIf { it.first == state.selected.id }?.let {
                        Text(it.second, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { controller.refreshReadiness(authorize = true) }, enabled = report?.checking != true) {
                        Icon(Icons.Default.Refresh, null, Modifier.size(16.dp))
                        Text(tr(R.string.workspace_check_again), Modifier.padding(start = 6.dp))
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val preset = state.selected.preset
                    if (preset == null) {
                        Button(onClick = { onDesktop(null) }, enabled = report?.failed("legacy-desktop") != true) {
                            Text(tr(R.string.text_start_niri_desktop))
                        }
                    } else for (action in preset.launchActions) {
                        val launch = {
                            if (action.kind == GuestActionKind.Wayland) onDesktop(action)
                            else controller.start(action = action)
                        }
                        val enabled = report?.failed("action:" + action.id) != true
                        if (action == preset.primaryAction) Button(onClick = launch, enabled = enabled) { Text(action.label) }
                        else FilledTonalButton(onClick = launch, enabled = enabled) { Text(action.label) }
                    }
                    if (preset?.showUserShell != false) FilledTonalButton(onClick = { controller.start() }) {
                        Text(tr(R.string.text_open_terminal))
                    }
                    if (preset?.showAdminShell != false) FilledTonalButton(onClick = { controller.start(admin = true) }) {
                        Text(tr(R.string.workspace_admin_terminal))
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val count = state.settings.keyMap.size + state.settings.androidKeyMap.size
            val display = "${state.settings.refreshHz} Hz · " + desktopGeometry(state.settings).resolve(state.settings).dimensionLabel()
            val input = if (count == 0) tr(R.string.text_hardware_keys_and_touch_controls) else tr(R.string.text_1_hardware_key_mappings, count)
            if (maxWidth >= 580.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    QuickSetting(SettingSection.Display, display, Modifier.weight(1f), onSettings)
                    QuickSetting(SettingSection.Input, input, Modifier.weight(1f), onSettings)
                }
            } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickSetting(SettingSection.Display, display, Modifier.fillMaxWidth(), onSettings)
                QuickSetting(SettingSection.Input, input, Modifier.fillMaxWidth(), onSettings)
            }
        }
        if (state.terminal != null) TerminalPane(state.terminal)
        else if (state.logs.isNotEmpty()) TerminalHistory(state.logs)
    }
}

@Composable
internal fun WorkspaceHero(title: String, graphic: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = RoundedCornerShape(30.dp)) {
        Row(Modifier.fillMaxWidth().padding(25.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.headlineMedium)
                content()
            }
            Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = .30f), shape = RoundedCornerShape(24.dp)) {
                Box(Modifier.size(82.dp), contentAlignment = Alignment.Center) { graphic() }
            }
        }
    }
}

@Composable
private fun QuickSetting(section: SettingSection, detail: String, modifier: Modifier, onSettings: (SettingSection) -> Unit) {
    Surface(onClick = { onSettings(section) }, modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(23.dp)) {
        Row(Modifier.fillMaxWidth().padding(15.dp), horizontalArrangement = Arrangement.spacedBy(13.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(13.dp)) {
                SettingGlyph(section, Modifier.size(44.dp).padding(10.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(section.title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Containers(state: WorkspaceState, controller: WorkspaceController,
    configure: (Distribution) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var naming by rememberSaveable { mutableStateOf(false) }
    var attaching by rememberSaveable { mutableStateOf(false) }
    var downloading by rememberSaveable { mutableStateOf(false) }
    var downloadingPreset by rememberSaveable { mutableStateOf(false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { controller.importRootfs(it, name) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsPanel(tr(R.string.text_distribution)) {
            for (distribution in state.distributions) {
                val selected = distribution.id == state.selected?.id
                Surface(onClick = { controller.select(distribution) }, modifier = Modifier.fillMaxWidth(),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(14.dp)) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SettingGlyph(SettingSection.Linux, Modifier.size(22.dp))
                        Column(Modifier.weight(1f)) {
                            Text(distribution.name, style = MaterialTheme.typography.titleMedium)
                            distribution.release?.let {
                                Text(listOfNotNull(it.label.takeIf { name -> name != distribution.name },
                                    it.target).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            distribution.external?.let {
                                Text(tr(R.string.text_chroot_only_1_2, it.user, it.path),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (selected) Text(tr(R.string.text_active), style = MaterialTheme.typography.labelMedium)
                        IconButton(onClick = { configure(distribution) }, enabled = !state.running) {
                            Icon(Icons.Default.Settings, tr(R.string.container_settings))
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { downloading = true }, enabled = !state.running && !state.importing) { Text(tr(R.string.text_download_a_distribution)) }
                FilledTonalButton(onClick = { downloadingPreset = true }, enabled = !state.running && !state.importing) {
                    Text(tr(R.string.workspace_guest_preset))
                }
                FilledTonalButton(onClick = { naming = true }, enabled = !state.running && !state.importing) { Text(tr(R.string.text_import_local_archive)) }
                TextButton(onClick = { attaching = true }, enabled = !state.running && !state.importing) { Text(tr(R.string.text_link_existing_root_filesystem)) }
            }
            if (state.importing && state.rootfs.downloading == null) CircularProgressIndicator()
        }
    }
    if (downloading) RootfsDownloadDialog(state, controller) { downloading = false }
    if (downloadingPreset) RootfsDownloadDialog(state, controller, presetMode = true) { downloadingPreset = false }
    if (naming) EditDialog(tr(R.string.text_import_distribution), listOf(EditField(tr(R.string.text_distribution_name), name, tr(R.string.text_choose_a_tar_or_tar_gz_file))),
        { naming = false }, confirmLabel = tr(R.string.text_choose_file)) { (value) ->
        require(value.trim().length in 1..80) { tr(R.string.text_enter_1_to_80_characters) }
        name = value.trim()
        open.launch(arrayOf("*/*"))
    }
    if (attaching) EditDialog(tr(R.string.text_link_existing_root_filesystem), listOf(
        EditField(tr(R.string.text_distribution_name), "Fedora"),
        EditField(tr(R.string.text_root_filesystem_path), "/data/local/fedora-chroot/rootfs", tr(R.string.text_linux_root_filesystem_under_data_local)),
        EditField(tr(R.string.text_linux_username), "w57736e", tr(R.string.text_use_an_existing_non_root_account_chroot_only)),
    ), { attaching = false }, confirmLabel = tr(R.string.text_connect)) { (label, path, user) ->
        controller.attachRootfs(label, path, user)
    }
}

private enum class DebugSection { Probe, Logs }

@Composable
private fun Debug(state: WorkspaceState, controller: WorkspaceController, onGraphics: (Int?) -> Unit,
    onGuestPreset: (Int) -> Unit) {
    var section by rememberSaveable { mutableStateOf(DebugSection.Probe) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(section == DebugSection.Probe, { section = DebugSection.Probe }, label = { Text(tr(R.string.probe_settings)) })
            FilterChip(section == DebugSection.Logs, { section = DebugSection.Logs }, label = { Text(tr(R.string.text_session_log)) })
        }
        when (section) {
            DebugSection.Probe -> DebugProbeSettings(state, controller, onGraphics, onGuestPreset)
            DebugSection.Logs -> SessionLogs(state, controller)
        }
    }
}

@Composable
private fun SessionLogs(state: WorkspaceState, controller: WorkspaceController) {
    var exportText by remember { mutableStateOf("") }
    val exportLog = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) controller.exportLog(uri, exportText)
        exportText = ""
    }
    var selectableLog by remember { mutableStateOf(false) }
    var archive by rememberSaveable { mutableStateOf<Long?>(null) }
    val date = remember { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM) }
    val entries = state.logHistory
    val chosen = entries.firstOrNull { it.time == archive } ?: if (state.running) null else entries.firstOrNull()
    val text = chosen?.text ?: state.logs
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (text.isBlank() && entries.isEmpty()) Text(tr(R.string.no_session_logs))
        else SettingsPanel(tr(R.string.text_session_log)) {
            val live = Long.MIN_VALUE
            val choices = (if (state.running) listOf(live) else emptyList()) + entries.map { it.time }
            if (choices.isNotEmpty()) CatalogSelect(tr(R.string.text_session_log), chosen?.time ?: live, choices, { time ->
                if (time == live) tr(R.string.current_session_log) else {
                    val entry = entries.first { it.time == time }
                    val timestamp = date.format(java.util.Date(time))
                    if (entry.distribution.isEmpty()) timestamp else "${entry.distribution} · $timestamp"
                }
            }) { time -> archive = time.takeUnless { it == live } }
            if (text.isNotBlank()) TerminalHistory(text)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { selectableLog = true }, enabled = text.isNotBlank()) {
                    Text(tr(R.string.select_log_text))
                }
                TextButton(onClick = {
                    exportText = text
                    exportLog.launch("workspace-session.log")
                }, enabled = text.isNotBlank()) { Text(tr(R.string.text_export_log)) }
            }
            if (selectableLog) {
                val plain = remember(text) { text.replace(logEscape, "").replace("\r\n", "\n") }
                AlertDialog(onDismissRequest = { selectableLog = false },
                    title = { Text(tr(R.string.text_session_log)) },
                    text = {
                        SelectionContainer {
                            Text(plain, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace))
                        }
                    },
                    confirmButton = { TextButton(onClick = { selectableLog = false }) { Text(tr(R.string.workspace_close)) } })
            }
        }
    }
}

private val logEscape = Regex("\u001b(?:\\[[0-?]*[ -/]*[@-~]|\\][^\u0007\u001b]*(?:\u0007|\u001b\\\\)|[@-_])")
