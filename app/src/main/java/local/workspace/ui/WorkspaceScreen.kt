package local.workspace.ui

import local.workspace.R
import local.workspace.tr

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Rational
import android.window.BackEvent
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import kotlin.math.roundToInt
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.display.GraphicsProbe
import local.workspace.display.DesktopOutput
import local.workspace.display.DesktopInputPort
import local.workspace.display.desktopGeometry
import local.workspace.display.dimensionLabel
import local.workspace.input.rememberPhysicalTypingKeyboard
import local.workspace.model.DesktopBackAction
import local.workspace.model.DesktopOverlayMemory
import local.workspace.model.DisplayPath
import local.workspace.model.Distribution
import local.workspace.model.StatisticsMetric
import local.workspace.model.StatisticsPreferences
import local.workspace.model.TerminalShortcutPreferences
import local.workspace.model.corner
import local.workspace.model.placement
import local.workspace.preset.GuestAction
import local.workspace.preset.GuestActionKind
import local.workspace.runtime.DesktopSession
import local.workspace.terminal.TerminalHistory
import local.workspace.terminal.TerminalBuffer
import local.workspace.terminal.TerminalPane
import local.workspace.terminal.rememberTerminalHistory
import local.workspace.terminal.barHeight

private val pageVerticalPadding = 20.dp

private data class HomeTerminalInput(
    val touchKeys: TerminalShortcutPreferences?,
    val autoKeyboard: Boolean,
    val avoidCutout: Boolean,
    val persistZoom: (Int) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun WorkspaceScreen(state: WorkspaceState, controller: WorkspaceController) {
    val stack = rememberNavBackStack(WorkspaceTab.Home)
    val paneSelections = rememberSaveable { mutableStateOf(Bundle()) }
    val settingsStates = rememberSaveableStateHolder()
    val navigation = remember(stack, paneSelections) { WorkspaceNavigation(stack, paneSelections) }
    val currentRoute = navigation.current
    var desktop by remember { mutableStateOf<DesktopSession?>(null) }
    val workbenchVisible = currentRoute == WorkspaceTab.Home && desktop == null
    DisposableEffect(controller, workbenchVisible) {
        controller.workbenchVisible(workbenchVisible)
        onDispose { controller.workbenchVisible(false) }
    }
    val homeScroll = rememberScrollState()
    val containerId = state.selected?.id
    val sessionTerminal = state.terminal?.takeIf { containerId != null && state.lastLaunch?.distributionId == containerId }
    val savedTranscript = containerId?.let { id ->
        state.logHistory.firstOrNull { it.distributionId == id }?.text?.takeIf(String::isNotEmpty)
    }
    val history = rememberTerminalHistory(
        savedTranscript.takeIf { sessionTerminal == null &&
            (currentRoute == WorkspaceTab.Home || currentRoute is FullscreenTerminal) },
    )
    val homeTerminal = sessionTerminal ?: history
    val keyboardConnected = rememberPhysicalTypingKeyboard()
    val shortcuts = state.appearance.terminalShortcuts
    val touchKeys = shortcuts.takeIf { it.visible(keyboardConnected) }
    val homeMinimumHeight = if (touchKeys != null && state.running && sessionTerminal?.interactive == true) {
        val fontSize = LocalTerminalFontSize.current
        touchKeys.density.barHeight + 30.dp + with(LocalDensity.current) { fontSize.toPx().toDp() * 1.35f }
    } else 0.dp
    var homeTerminalFocused by remember(homeTerminal) { mutableStateOf(false) }
    val interfaceSize = MaterialTheme.typography.bodyMedium.fontSize.value.roundToInt()
    val terminalInput = HomeTerminalInput(touchKeys, !keyboardConnected, state.appearance.terminalAvoidCutout) { size ->
        controller.rememberTerminalZoom(size, interfaceSize)
    }
    val homeTerminalPane = remember(homeTerminal) {
        movableContentOf<Boolean, Dp, (() -> Unit)?, HomeTerminalInput> { fullscreen, height, toggle, input ->
            if (homeTerminal != null) TerminalPane(homeTerminal, height = height,
                fullscreen = fullscreen, toggleFullscreen = toggle, persistZoom = input.persistZoom,
                touchKeys = input.touchKeys, autoKeyboard = input.autoKeyboard, avoidCutout = input.avoidCutout,
                onFocusChanged = { homeTerminalFocused = it && !fullscreen })
        }
    }
    val fullscreen = currentRoute as? FullscreenTerminal
    val fullscreenAllowed = fullscreen != null && homeTerminal != null &&
        (!fullscreen.session || (state.running && state.terminal === homeTerminal))
    val removedContainer = (currentRoute as? SettingsPage)?.containerId?.let { id ->
        state.distributions.none { it.id == id }
    } == true
    LaunchedEffect(currentRoute, fullscreenAllowed, removedContainer) {
        if (fullscreen != null && !fullscreenAllowed && navigation.current == fullscreen) navigation.back()
        if (removedContainer && navigation.current == currentRoute) navigation.openTab(WorkspaceTab.Containers)
        if (currentRoute != WorkspaceTab.Home) homeTerminalFocused = false
    }
    if (!fullscreenAllowed) SetSystemBarAppearance(darkIcons = !useDarkTheme(state.appearance.mode))
    if (desktop != null) {
        val current = checkNotNull(desktop)
        val close = { controller.stop(); desktop = null }
        val input = remember(current) { DesktopInputPort() }
        val options = current.settings.desktop
        val overlay = state.appearance.desktopOverlays
        var overlays by remember(current) { mutableStateOf(
            if (options.rememberOverlays) controller.desktopOverlays(current.containerId) else DesktopOverlayMemory()
        ) }
        fun updateOverlays(value: DesktopOverlayMemory) {
            if (value == overlays) return
            overlays = value
            if (options.rememberOverlays) controller.rememberDesktopOverlays(current.containerId, value)
        }
        val handlePlacement = overlays.handle ?: overlay.handlePlacement ?: (overlay.handleCorner ?: options.toolbarEdge.corner).placement
        val shortcutsPlacement = overlays.shortcuts ?: overlay.shortcutsPlacement ?: overlay.shortcutsCorner.placement
        val showDesktopShortcuts = overlays.shortcutsVisible == true
        val controlsOpen = options.controlsEnabled && (overlays.controlsOpen ?: options.toolbarInitiallyVisible)
        val expandControls: (Boolean) -> Unit = { open ->
            if (options.controlsEnabled) {
                if (open) input.releaseCapture?.invoke()
                updateOverlays(overlays.copy(controlsOpen = open))
            }
        }
        val visibleOutput = current.settings.display != DisplayPath.Headless
        var orientation by remember(current) { mutableStateOf(options.orientation) }
        var touch by remember(current) { mutableStateOf(current.settings.touch) }
        val readings = remember(current) { mutableStateOf<FrameSample?>(null) }
        var stats by remember(current) { mutableStateOf(options.statistics.copy(
            enabled = overlays.statisticsVisible ?: options.statistics.enabled,
            placementOverride = overlays.statistics ?: options.statistics.placementOverride,
        )) }
        val changeStats: (StatisticsPreferences) -> Unit = { next ->
            if (stats.enabled != next.enabled) readings.value = null
            updateOverlays(overlays.copy(
                statisticsVisible = if (stats.enabled != next.enabled) next.enabled else overlays.statisticsVisible,
                statistics = if (stats.placement != next.placement) next.placement else overlays.statistics,
            ))
            stats = next
        }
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
        val dimensions = desktopGeometry(current.settings, orientation).resolve(current.settings)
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
        if (visibleOutput && !inPictureInPicture) ImmersiveSystemBars()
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
            if (controlsOpen) {
                expandControls(false)
                lastBack = null
            } else if (lastBack?.let { now - it <= options.doubleBackMillis } == true) {
                navigation.openTab(WorkspaceTab.Home)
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
        val collectStats = stats.enabled && visibleOutput && !inPictureInPicture
        Box(Modifier.fillMaxSize()) {
            DesktopOutput(current, input, { expandControls(!controlsOpen) }, orientation, touch, collectStats = collectStats,
                trackLow = StatisticsMetric.Low in stats,
                onStats = { readings.value = FrameSample.append(readings.value, it, StatisticsMetric.Graph in stats) }, onReady = {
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
            if (!firstFrame && visibleOutput) {
                Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!frameTimeout) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(tr(if (frameTimeout) R.string.workspace_frame_missing else R.string.workspace_frame_wait))
                    }
                }
            }
            if (!inPictureInPicture) {
                val overlayInsets = desktopOverlayInsets(options.avoidCutout)
                val safeStart = desktopOverlayStartInsets(overlayInsets)
                BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(overlayInsets).padding(desktopOverlayEdgeGap)) {
                    if (collectStats) EdgeDock(stats.placement, { changeStats(stats.copy(placementOverride = it)) },
                        initialInsets = safeStart.takeIf { overlays.statistics == null }) { grip ->
                        FrameStatisticsOverlay(stats, readings, Modifier.then(grip), allowBlur = !controlsOpen)
                    }
                    if (options.toolbarEnabled && showDesktopShortcuts && visibleOutput) {
                        DesktopShortcutWindow(overlay.shortcutKeys(state.appearance.terminalShortcuts), shortcutsPlacement,
                            { updateOverlays(overlays.copy(shortcuts = it)) }, overlay.snapToEdge, input,
                            initialInsets = safeStart.takeIf { overlays.shortcuts == null })
                    }
                    if (options.controlsEnabled) {
                        DesktopControlOverlay(input, options, handlePlacement, { updateOverlays(overlays.copy(handle = it)) },
                            overlay.snapToEdge, overlay.iconRevision, controlsOpen, expandControls, visibleOutput,
                            showDesktopShortcuts, {
                                updateOverlays(overlays.copy(shortcutsVisible = !showDesktopShortcuts))
                                if (showDesktopShortcuts) input.clearModifiers()
                            }, stats, changeStats, current, orientation, { orientation = it }, touch, { touch = it }, close,
                            initialInsets = safeStart.takeIf { overlays.handle == null })
                    }
                }
            }
        }
        return
    }
    val notices = remember { SnackbarHostState() }
    LaunchedEffect(controller, notices) {
        controller.notices.collect { message ->
            notices.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Short)
        }
    }
    fun back() {
        notices.currentSnackbarData?.dismiss()
        val probe = navigation.current as? DisplayProbePage
        if (probe != null) controller.completeDisplayProbe(probe.started, tr(R.string.text_stop_display_probe))
        navigation.back()
    }
    fun openTab(tab: WorkspaceTab) {
        notices.currentSnackbarData?.dismiss()
        navigation.openTab(tab)
    }
    if (currentRoute is WorkspaceTab || currentRoute is SettingsPage) RootfsOperationDialog(state, controller)

    // NavDisplay keeps entries while they are on the stack. Read the latest controller state in each retained entry.
    val renderEntry by rememberUpdatedState<@Composable (WorkspaceRoute, PageViewport) -> Unit>({ route, viewport ->
        when (route) {
            is DisplayProbePage -> {
                if (navigation.current == route) {
                    fun closeProbe(result: String) {
                        if (navigation.current != route) return
                        controller.completeDisplayProbe(route.started, result)
                        navigation.back()
                    }
                    Box(Modifier.fillMaxSize()) {
                        GraphicsProbe(controller.probeConfiguration(route.profile), controller::append) {
                            controller.message(it)
                            closeProbe(it)
                        }
                        TextButton(
                            onClick = { closeProbe(tr(R.string.text_stop_display_probe)) },
                            modifier = Modifier.align(Alignment.TopEnd).padding(36.dp),
                        ) { Text(tr(R.string.text_stop_display_probe)) }
                    }
                }
            }
            is FullscreenTerminal -> {
                val active = navigation.current == route && fullscreenAllowed
                if (homeTerminal != null) FullscreenTerminalSurface(homeTerminal, active) {
                    if (active) homeTerminalPane(true, 0.dp, null, terminalInput)
                }
            }
            else -> WorkspacePage(
                route, state, controller, navigation, settingsStates, viewport,
                home = { expanded, homeViewportHeight ->
                    val active = navigation.current == WorkspaceTab.Home
                    // During a preview, only the foreground entry may own the live PTY view.
                    val preview = if (!active) {
                        val transcript = remember(sessionTerminal, savedTranscript) {
                            if (sessionTerminal != null) controller.logSnapshot() else savedTranscript
                        }
                        rememberTerminalHistory(transcript?.takeLast(32 * 1024)?.takeIf(String::isNotEmpty))
                    } else null
                    val dockToKeyboard = active && homeTerminalFocused && WindowInsets.ime.getBottom(LocalDensity.current) > 0
                    BoxWithConstraints(Modifier.fillMaxSize().imePadding().clipToBounds(), contentAlignment = Alignment.TopCenter) {
                        val end = homeScroll.maxValue
                        if (active && homeTerminalFocused && end != Int.MAX_VALUE) LaunchedEffect(homeTerminal, end, dockToKeyboard) {
                            if (dockToKeyboard) homeScroll.scrollTo(end) else homeScroll.animateScrollTo(end)
                        }
                        val preferredHeight = (homeViewportHeight * (state.appearance.homeTerminalHeightPercent / 100f))
                            .coerceAtLeast(homeMinimumHeight)
                        val bottomPadding = if (dockToKeyboard) 0.dp else pageVerticalPadding
                        val terminalHeight = preferredHeight.coerceAtMost((maxHeight - bottomPadding).coerceAtLeast(0.dp))
                        val terminalContent: (@Composable () -> Unit)? = when {
                            active && homeTerminal != null -> {
                                {
                                    homeTerminalPane(false, terminalHeight, {
                                        navigation.push(FullscreenTerminal(session = state.running && state.terminal === homeTerminal))
                                    }, terminalInput)
                                }
                            }
                            preview != null -> { { TerminalPane(preview, terminalHeight) } }
                            else -> null
                        }
                        val horizontalPadding = if (expanded) 30.dp else 16.dp
                        Home(
                            state, controller,
                            modifier = Modifier.widthIn(max = 1130.dp).fillMaxWidth().verticalScroll(homeScroll)
                                .heightIn(min = if (dockToKeyboard) maxHeight else 0.dp)
                                .padding(start = horizontalPadding, end = horizontalPadding,
                                    top = pageVerticalPadding, bottom = bottomPadding),
                            dockToKeyboard = dockToKeyboard,
                            onContainers = { openTab(WorkspaceTab.Containers) },
                            onDesktop = { action ->
                                desktop = controller.prepareDesktop(action = action)
                            }, onConfigure = {
                                state.selected?.let { container ->
                                    openTab(WorkspaceTab.Containers)
                                    navigation.openContainer(container.id)
                                    navigation.openDetail(container.id, SettingSection.Linux, SettingDetail.Configuration, viewport.twoPane)
                                }
                            }, terminal = terminalContent,
                        ) { destination ->
                            openTab(WorkspaceTab.Settings)
                            navigation.openSection(null, destination, viewport.twoPane)
                        }
                    }
                },
                openProbe = { profile ->
                    controller.beginDisplayProbe()
                    navigation.push(DisplayProbePage(profile, System.currentTimeMillis()))
                },
                openGuestProbe = { profile -> desktop = controller.prepareDesktop(profile) },
            )
        }
    })
    val motion = MaterialTheme.motionScheme
    val startToEnd = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    WorkspaceFrame(currentRoute, state, controller, notices, ::back, ::openTab, homeTerminalFocused, homeMinimumHeight) { viewport ->
        LaunchedEffect(viewport.twoPane) {
            if (viewport.twoPane) navigation.promoteSettingsPane()
        }
        NavDisplay(
            backStack = navigation.backStack,
            modifier = Modifier.fillMaxSize().clipToBounds(),
            onBack = ::back,
            transitionSpec = {
                val from = initialState.entries.lastOrNull()?.metadata?.get(workspaceRouteMetadata) as? WorkspaceRoute
                val to = targetState.entries.lastOrNull()?.metadata?.get(workspaceRouteMetadata) as? WorkspaceRoute
                val direction = if (from != null && to != null && from.tab.ordinal > to.tab.ordinal && from.tab != to.tab) -1 else 1
                workspacePageMotion(motion, startToEnd * direction)
            },
            popTransitionSpec = { workspacePageMotion(motion, -startToEnd) },
            predictivePopTransitionSpec = { edge ->
                workspacePageMotion(motion, if (edge == BackEvent.EDGE_RIGHT) 1 else -1, travel = .22f)
            },
            entryProvider = { key ->
                NavEntry(key, metadata = mapOf(workspaceRouteMetadata to key)) {
                    renderEntry(it as WorkspaceRoute, viewport)
                }
            },
        )
    }
    if ((currentRoute is WorkspaceTab || currentRoute is SettingsPage) && !state.rootfs.installVisible) {
        AppUpdatePrompt(controller.appUpdates, controller::message)
    }
}

private const val workspaceRouteMetadata = "walden.workspace.route"

private data class PageViewport(val expanded: Boolean, val twoPane: Boolean, val homeHeight: Dp)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WorkspaceFrame(
    route: WorkspaceRoute,
    state: WorkspaceState,
    controller: WorkspaceController,
    notices: SnackbarHostState,
    back: () -> Unit,
    openTab: (WorkspaceTab) -> Unit,
    homeTerminalFocused: Boolean,
    homeMinimumHeight: Dp,
    content: @Composable (PageViewport) -> Unit,
) {
    val settingsPage = route as? SettingsPage
    val tab = route.tab
    val distribution = settingsPage?.containerId?.let { id -> state.distributions.firstOrNull { it.id == id } }
    val edgeToEdge = route is FullscreenTerminal || route is DisplayProbePage
    val motion = MaterialTheme.motionScheme
    val brand = tab == WorkspaceTab.Home
    val title = if (brand) tr(R.string.workspace_app_name)
        else settingsPage?.detail?.title ?: settingsPage?.section?.title ?: distribution?.name ?: tab.label

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val expanded = maxWidth >= 840.dp
        val twoPane = maxWidth >= if (expanded) 930.dp else 822.dp
        val density = LocalDensity.current
        val ime = WindowInsets.ime
        val safeTop = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
        var topBarHeight by remember { mutableStateOf(0.dp) }
        var bottomBarHeight by remember { mutableStateOf(0.dp) }
        val terminalPreferredHeight = ((maxHeight - topBarHeight - (if (expanded) 0.dp else bottomBarHeight) -
            pageVerticalPadding * 2).coerceAtLeast(0.dp) * (state.appearance.homeTerminalHeightPercent / 100f))
            .coerceAtLeast(homeMinimumHeight)
        val keyboardHeight = with(density) { ime.getBottom(this).toDp() }
        val compactTerminalDock = maxWidth < 600.dp && route == WorkspaceTab.Home &&
            homeTerminalFocused && keyboardHeight > 0.dp && terminalPreferredHeight > maxHeight - keyboardHeight - topBarHeight
        val direction = LocalLayoutDirection.current
        Scaffold(
            contentWindowInsets = if (edgeToEdge) WindowInsets(0, 0, 0, 0) else androidx.compose.material3.ScaffoldDefaults.contentWindowInsets,
            snackbarHost = { if (!edgeToEdge) SnackbarHost(notices) },
            topBar = {
                if (!edgeToEdge && !compactTerminalDock) TopAppBar(
                    modifier = Modifier.onSizeChanged { with(density) { topBarHeight = it.height.toDp() } },
                    title = {
                        AnimatedContent(brand to title, transitionSpec = {
                            fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                        }, label = "Page title") { (showBrand, text) ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (showBrand) Image(painterResource(R.drawable.workspace_mark), null, Modifier.size(32.dp))
                                Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    },
                    navigationIcon = {
                        if (!brand) IconButton(onClick = back) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, tr(R.string.text_back))
                        }
                    },
                    actions = {
                        if (distribution != null && settingsPage?.detail == null)
                            ContainerSettingsResetAction(distribution, state, controller)
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            },
            bottomBar = {
                if (!edgeToEdge && !expanded) WorkspaceBottomNavigation(tab, openTab,
                    Modifier.onSizeChanged { with(density) { bottomBarHeight = it.height.toDp() } })
            },
        ) { inset ->
            val pageInsets = if (compactTerminalDock) PaddingValues(
                start = inset.calculateStartPadding(direction), end = inset.calculateEndPadding(direction),
                top = safeTop, bottom = inset.calculateBottomPadding(),
            ) else inset
            Row(Modifier.fillMaxSize().padding(pageInsets).consumeWindowInsets(pageInsets)) {
                if (!edgeToEdge && expanded) WorkspaceRail(tab, openTab)
                BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                    val headerSpace = if (compactTerminalDock) (topBarHeight - safeTop).coerceAtLeast(0.dp) else 0.dp
                    val homeHeight = (maxHeight - headerSpace - pageVerticalPadding * 2).coerceAtLeast(0.dp)
                    content(PageViewport(expanded, twoPane, homeHeight))
                }
            }
        }
    }
}

@Composable
private fun WorkspacePage(
    route: WorkspaceRoute,
    state: WorkspaceState,
    controller: WorkspaceController,
    navigation: WorkspaceNavigation,
    settingsStates: SaveableStateHolder,
    viewport: PageViewport,
    home: @Composable (Boolean, Dp) -> Unit,
    openProbe: (Int?) -> Unit,
    openGuestProbe: (Int) -> Unit,
) {
    val settingsPage = route as? SettingsPage
    val containerId = settingsPage?.containerId
    val twoPane = viewport.twoPane
    when {
        route == WorkspaceTab.Home -> home(viewport.expanded, viewport.homeHeight)
        route == WorkspaceTab.Settings || settingsPage != null -> {
            val distribution = containerId?.let { id -> state.distributions.firstOrNull { it.id == id } }
            val section = settingsPage?.section ?: if (twoPane) navigation.paneSection(containerId) else null
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                settingsStates.SaveableStateProvider(route.toString()) {
                    SettingsWorkspace(state, controller, distribution, section, settingsPage?.detail,
                        twoPane, viewport.homeHeight,
                        onSection = { navigation.openSection(containerId, it, twoPane) },
                        onDetail = { detail ->
                            navigation.openDetail(containerId, section ?: SettingSection.entries.first(), detail, twoPane)
                        })
                }
            }
        }
        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 960.dp).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = if (viewport.expanded) 30.dp else 16.dp, vertical = pageVerticalPadding),
            ) {
                item {
                    if (route == WorkspaceTab.Containers) Containers(state, controller) {
                        navigation.openContainer(it.id)
                    } else Debug(state, controller, openProbe, openGuestProbe)
                }
            }
        }
    }
}

@Composable
private fun SetSystemBarAppearance(darkIcons: Boolean) {
    val window = (LocalContext.current as? ComponentActivity)?.window ?: return
    SideEffect {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = darkIcons
            isAppearanceLightNavigationBars = darkIcons
        }
    }
}

@Composable
private fun FullscreenTerminalSurface(terminal: TerminalBuffer, active: Boolean, content: @Composable () -> Unit) {
    val terminalBackground by terminal.background.collectAsState()
    val palette = LocalTerminalPalette.current
    val background = Color(terminalBackground.takeUnless { it == 0 } ?: palette.background)
    if (active) {
        DisposableEffect(terminal) {
            terminal.trackViewportBackground(true)
            onDispose { terminal.trackViewportBackground(false) }
        }
        SetSystemBarAppearance(darkIcons = background.luminance() > .179f)
        ImmersiveSystemBars()
    }
    Surface(Modifier.fillMaxSize(), color = background) {
        Box(Modifier.fillMaxSize().imePadding()) { content() }
    }
}

@Composable
private fun ImmersiveSystemBars() {
    val window = (LocalContext.current as? ComponentActivity)?.window ?: return
    DisposableEffect(window) {
        val decorView = window.decorView
        val controller = WindowCompat.getInsetsController(window, decorView)
        val behavior = controller.systemBarsBehavior
        val enforceNavContrast = window.isNavigationBarContrastEnforced
        val bars = WindowInsetsCompat.Type.systemBars()
        window.isNavigationBarContrastEnforced = false
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(bars)
        val onFocus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) controller.hide(bars)
        }
        decorView.viewTreeObserver.addOnWindowFocusChangeListener(onFocus)
        onDispose {
            decorView.viewTreeObserver.removeOnWindowFocusChangeListener(onFocus)
            controller.systemBarsBehavior = behavior
            window.isNavigationBarContrastEnforced = enforceNavContrast
            controller.show(bars)
        }
    }
}

@Composable
private fun Home(state: WorkspaceState, controller: WorkspaceController, modifier: Modifier, dockToKeyboard: Boolean,
    onContainers: () -> Unit, onDesktop: (GuestAction) -> Unit, onConfigure: () -> Unit,
    terminal: (@Composable () -> Unit)?, onSettings: (SettingSection) -> Unit) {
    val selected = state.selected
    val report = state.readiness?.takeIf { it.distributionId == selected?.id }
    var details by rememberSaveable(selected?.id) { mutableStateOf(false) }
    if (details && selected != null && !state.importing) {
        ReadinessDialog(state, refresh = controller::refreshReadiness, connectShizuku = controller::shizuku,
            close = { details = false })
    }
    Column(modifier) {
        val colors = MaterialTheme.colorScheme
        val statusBackground = colors.onPrimaryContainer.copy(alpha = .10f).compositeOver(colors.primaryContainer)
        val statusColors = ButtonDefaults.textButtonColors(containerColor = statusBackground,
            contentColor = colors.onPrimaryContainer, disabledContainerColor = statusBackground,
            disabledContentColor = colors.onPrimaryContainer.copy(alpha = .50f))
        WorkspaceHero(state.selected?.name ?: tr(R.string.text_run_linux), graphicMinWidth = 580.dp,
            graphic = { SettingGlyph(SettingSection.Linux, Modifier.size(44.dp)) }) {
            if (state.selected == null) {
                Button(onClick = onContainers) { Text(tr(R.string.text_open_containers)) }
            } else if (state.running) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(onClick = controller::stop) { Text(tr(R.string.text_stop_session)) }
                    if (state.terminal != null) TextButton(onClick = { details = true }, colors = statusColors) {
                        Text(tr(R.string.workspace_check_details))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.padding(start = 6.dp).size(18.dp))
                    }
                }
            } else {
                TextButton(onClick = { details = true }, enabled = !state.importing, colors = statusColors) {
                    ReadinessGlyph(report, Modifier.size(18.dp))
                    Text(tr(readinessStatus(report)), Modifier.padding(start = 8.dp))
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, tr(R.string.workspace_check_details),
                        modifier = Modifier.padding(start = 8.dp).size(18.dp))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val configuration = state.selected.configuration.launch
                    for ((label, action, primary, admin) in launchButtons(configuration, state.selected.hasNonRootAccount)) {
                        val launch = {
                            when {
                                action == null -> controller.start(admin = admin)
                                action.kind == GuestActionKind.Wayland -> onDesktop(action)
                                else -> controller.start(action = action)
                            }
                        }
                        val enabled = !state.importing && (action == null || report?.failed("action:" + action.id) != true)
                        if (primary) Button(onClick = launch, enabled = enabled) { Text(label) }
                        else FilledTonalButton(onClick = launch, enabled = enabled) { Text(label) }
                    }
                    if (configuration.actions.isEmpty()) TextButton(onClick = onConfigure, enabled = !state.importing) {
                        Text(tr(R.string.container_config_title))
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val count = state.settings.keyMap.size + state.settings.androidKeyMap.size
            val display = desktopGeometry(state.settings).resolve(state.settings).dimensionLabel()
            val refreshBadge = "${state.settings.refreshHz} Hz"
            val input = if (count == 0) tr(R.string.text_hardware_keys_and_touch_controls) else tr(R.string.text_1_hardware_key_mappings, count)
            if (maxWidth >= 580.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    QuickSetting(SettingSection.Display, display, Modifier.weight(1f), onSettings, refreshBadge)
                    QuickSetting(SettingSection.Input, input, Modifier.weight(1f), onSettings)
                }
            } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickSetting(SettingSection.Display, display, Modifier.fillMaxWidth(), onSettings, refreshBadge)
                QuickSetting(SettingSection.Input, input, Modifier.fillMaxWidth(), onSettings)
            }
        }
        if (terminal != null) {
            Spacer(Modifier.height(16.dp))
            if (dockToKeyboard) Spacer(Modifier.weight(1f))
            terminal()
        }
    }
}

@Composable
internal fun WorkspaceHero(title: String, graphicMinWidth: Dp = 0.dp,
    graphic: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = RoundedCornerShape(30.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val showGraphic = maxWidth >= graphicMinWidth
            Row(Modifier.fillMaxWidth().padding(25.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(title, style = MaterialTheme.typography.headlineMedium)
                    content()
                }
                if (showGraphic) {
                    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = .30f), shape = RoundedCornerShape(24.dp)) {
                        Box(Modifier.size(82.dp), contentAlignment = Alignment.Center) { graphic() }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickSetting(section: SettingSection, detail: String, modifier: Modifier, onSettings: (SettingSection) -> Unit, badge: String? = null) {
    Surface(onClick = { onSettings(section) }, modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(23.dp)) {
        Row(Modifier.fillMaxWidth().padding(15.dp), horizontalArrangement = Arrangement.spacedBy(13.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(13.dp)) {
                SettingGlyph(section, Modifier.size(44.dp).padding(10.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(section.title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            badge?.let { MetadataBadge(it) }
        }
    }
}

@Composable
private fun Containers(state: WorkspaceState, controller: WorkspaceController,
    configure: (Distribution) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var importUsername by rememberSaveable { mutableStateOf("") }
    var importRuntimePackages by rememberSaveable { mutableStateOf(true) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var attaching by rememberSaveable { mutableStateOf(false) }
    var downloading by rememberSaveable { mutableStateOf(false) }
    var downloadingPreset by rememberSaveable { mutableStateOf(false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { controller.importRootfs(it, name, importUsername, importRuntimePackages) }
    }
    val canCreate = !state.running && !state.importing && state.rootfs.install == null
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsPanel(tr(R.string.text_distribution)) {
            ContainerRows(state, controller, configure)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.rootfs.install != null) FilledTonalButton(onClick = controller::showRootfsInstall) {
                    Text(tr(if (state.rootfs.install.targetId == null) R.string.workspace_install_view else R.string.workspace_reset_title))
                }
                Button(onClick = { downloading = true }, enabled = canCreate) { Text(tr(R.string.text_download_a_distribution)) }
                FilledTonalButton(onClick = { downloadingPreset = true }, enabled = canCreate) {
                    Text(tr(R.string.workspace_guest_preset))
                }
                FilledTonalButton(onClick = { naming = true }, enabled = canCreate) { Text(tr(R.string.text_import_local_archive)) }
                TextButton(onClick = { attaching = true }, enabled = !state.running && !state.importing) { Text(tr(R.string.text_link_existing_root_filesystem)) }
            }
            if (state.importing && state.rootfs.install == null) CircularProgressIndicator()
        }
    }
    if (downloading) RootfsDownloadDialog(state, controller) { downloading = false }
    if (downloadingPreset) PresetCatalogDialog(state, controller) { downloadingPreset = false }
    if (naming) RootfsImportDialog(name, state.defaults.guestUsername, close = { naming = false }) { value, username, packages ->
        name = value
        importUsername = username
        importRuntimePackages = packages
        naming = false
        open.launch(arrayOf("*/*"))
    }
    if (attaching) EditDialog(tr(R.string.text_link_existing_root_filesystem), listOf(
        EditField(tr(R.string.text_distribution_name), ""),
        EditField(tr(R.string.text_root_filesystem_path), "", tr(R.string.text_linux_root_filesystem_under_data_local)),
        EditField(tr(R.string.text_linux_username), state.defaults.guestUsername,
            tr(R.string.text_use_an_existing_non_root_account_chroot_only), linkedAccount = true),
    ), { attaching = false }, confirmLabel = tr(R.string.text_connect)) { (label, path, user) ->
        controller.attachRootfs(label, path, user)
    }
}

private enum class DebugSection { Probe, Logs }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Debug(state: WorkspaceState, controller: WorkspaceController, onGraphics: (Int?) -> Unit,
    onGuestPreset: (Int) -> Unit) {
    var section by rememberSaveable { mutableStateOf(DebugSection.Probe) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PrimaryTabRow(selectedTabIndex = section.ordinal) {
            for (tab in DebugSection.entries) {
                Tab(selected = section == tab, onClick = { section = tab }, text = {
                    Text(tr(if (tab == DebugSection.Probe) R.string.probe_settings else R.string.text_session_log))
                })
            }
        }
        val motion = MaterialTheme.motionScheme
        val end = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
        val states = rememberSaveableStateHolder()
        AnimatedContent(section, Modifier.fillMaxWidth().clipToBounds(), transitionSpec = {
            workspacePageMotion(motion, if (targetState.ordinal > initialState.ordinal) end else -end, travel = .10f)
        }, label = "Debug tab") { active ->
            states.SaveableStateProvider(active.name) {
                when (active) {
                    DebugSection.Probe -> DebugProbeSettings(state, controller, onGraphics, onGuestPreset)
                    DebugSection.Logs -> SessionLogs(state, controller)
                }
            }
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
    val text = chosen?.text ?: controller.liveLog.collectAsState().value
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (text.isBlank() && entries.isEmpty()) Text(tr(R.string.no_session_logs))
        else SettingsPanel(tr(R.string.text_session_log)) {
            val live = Long.MIN_VALUE
            val choices = (if (state.running) listOf(live) else emptyList()) + entries.map { it.time }
            if (choices.isNotEmpty()) CatalogSelect(tr(R.string.text_session_log), chosen?.time ?: live, choices, { time ->
                if (time == live) tr(R.string.current_session_log) else {
                    val entry = entries.first { it.time == time }
                    val timestamp = date.format(java.util.Date(time))
                    if (entry.distribution.isEmpty()) timestamp else tr(R.string.session_log_entry, entry.distribution, timestamp)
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
