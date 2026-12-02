package com.w57736e.walden.ui

import android.os.Bundle
import android.view.ViewTreeObserver
import android.window.BackEvent
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import kotlin.math.roundToInt
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.display.GraphicsProbe
import com.w57736e.walden.input.rememberPhysicalTypingKeyboard
import com.w57736e.walden.model.TerminalShortcutPreferences
import com.w57736e.walden.runtime.DesktopSession
import com.w57736e.walden.terminal.TerminalBuffer
import com.w57736e.walden.terminal.TerminalPane
import com.w57736e.walden.terminal.barHeight
import com.w57736e.walden.terminal.rememberTerminalHistory
import com.w57736e.walden.tr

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
    desktop?.let { current ->
        DesktopSessionView(current, state.appearance, state.running, controller,
            onFinished = { desktop = null }, onReturnHome = { navigation.openTab(WorkspaceTab.Home) })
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
internal fun ImmersiveSystemBars() {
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
