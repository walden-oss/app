package com.w57736e.walden.launcher

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import android.os.SystemClock
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.model.StatisticsMetric
import com.w57736e.walden.ui.EdgeDock
import com.w57736e.walden.ui.FrameStatisticsOverlay
import com.w57736e.walden.ui.FrameSample
import com.w57736e.walden.display.DesktopInputPort
import com.w57736e.walden.display.OutputWindow
import com.w57736e.walden.ui.DesktopBackHandler
import com.w57736e.walden.ui.desktopPictureInPicture
import com.w57736e.walden.ui.handleBack
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.w57736e.walden.WorkspaceApplication
import com.w57736e.walden.input.FocusedWorkspaceKeyboard
import com.w57736e.walden.input.HardwareInputRouter
import com.w57736e.walden.ui.DesktopStartupStatus
import com.w57736e.walden.ui.WorkspaceTheme

class WaylandWindowActivity : ComponentActivity() {
    private val keyboard = HardwareInputRouter()
    private val input = DesktopInputPort()
    private lateinit var request: WindowRequest
    private var requestedWindow = 0
    private var bound = false
    private var activityStarted by mutableStateOf(false)
    private var session by mutableStateOf<AppWindowSession?>(null)
    private val windowId get() = requestedWindow.takeIf { it > 0 } ?: session?.firstId ?: 0

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val service = (binder as WaylandWindowService.Connection).service
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.systemBars() or
                android.view.WindowInsets.Type.displayCutout())
            val content = android.util.Size((metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(1),
                (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(1))
            session = service.open(request, requestedWindow, content)
            if (session == null) finishAndRemoveTask()
        }
        override fun onServiceDisconnected(name: ComponentName) { finishAndRemoveTask() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        request = WindowRequest.from(intent) ?: run { finishAndRemoveTask(); return }
        if (intent.action == pinnedAction) request = request.copy(session = savedInstanceState?.getString("session")
            ?: java.util.UUID.randomUUID().toString())
        requestedWindow = intent.data?.lastPathSegment?.toIntOrNull() ?: 0
        val service = Intent(this, WaylandWindowService::class.java)
        startForegroundService(service)
        bound = bindService(service, connection, BIND_AUTO_CREATE)
        val controller = (application as WorkspaceApplication).workspace
        setContent {
            val workspace by controller.state.collectAsState()
            val distribution = workspace.distributions.firstOrNull { it.id == request.container }
            val settings = remember(distribution, workspace.settingsRevision) { distribution?.let(controller::settingsFor) ?: workspace.defaults }
            WorkspaceTheme(workspace.appearance, workspace.fonts) {
                OutputWindow(settings)
                val bounds = LocalWindowInfo.current.containerSize
                val pip = desktopPictureInPicture(this, settings.desktop.pictureInPicture, bounds.width, bounds.height)
                val active = session
                val guest = active?.guest
                val id = windowId
                val top = active?.windows?.get(id)
                val closed = active?.ended == true || (active != null && id > 0 && top == null)
                LaunchedEffect(closed) { if (closed) finishAndRemoveTask() }
                LaunchedEffect(active, id) { if (id > 0) active?.focus(id, hasWindowFocus()) }
                LaunchedEffect(guest, top?.title, top?.appId) {
                    if (guest != null) {
                        val label = top?.title?.takeIf(String::isNotBlank) ?: guest.app.entry.name
                        title = label
                        @Suppress("DEPRECATION")
                        setTaskDescription(guest.app.icon?.let { ActivityManager.TaskDescription(label, it) }
                            ?: ActivityManager.TaskDescription.Builder().setLabel(label).setIcon(R.drawable.ic_guest_app).build())
                    }
                }
                val layers = if (active != null && top != null) active.children(id) else emptyList()
                var lastBack by remember(id) { mutableLongStateOf(0L) }
                DesktopBackHandler(this) {
                    val popup = layers.lastOrNull { it.popup }
                    val now = SystemClock.uptimeMillis()
                    when {
                        active == null -> finishAndRemoveTask()
                        popup != null -> active.closeWindow(popup.id)
                        top == null || now - lastBack <= settings.desktop.doubleBackMillis -> active.closeWindow(id)
                        else -> { lastBack = now; input.handleBack(settings.desktop.backAction) }
                    }
                }
                val bars = WindowInsets.systemBars.union(WindowInsets.ime)
                val insets = if (settings.desktop.avoidCutout) bars.union(WindowInsets.displayCutout) else bars
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (active != null && top != null && guest != null) AndroidView(
                        factory = { WindowLayers(it, active, guest.desktop, keyboard, id, input, settings) },
                        update = { it.show(layers, active.editorWindow, settings) },
                        modifier = Modifier.fillMaxSize().windowInsetsPadding(insets))
                    val stats = settings.desktop.statistics
                    if (activityStarted && !pip && stats.enabled && active != null && top != null && guest != null && id in active.presented) {
                        val view = LocalView.current
                        val samples = remember(active) { mutableStateOf<FrameSample?>(null) }
                        val scale = guest.desktop.windowScale
                        val size = remember(top.width, top.height, scale) {
                            scale.raster(scale.pixels(top.width)) to scale.raster(scale.pixels(top.height))
                        }
                        DisposableEffect(active, id, stats.metrics, size) {
                            val subscription = active.observeStats(StatisticsMetric.Low in stats) { frame ->
                                samples.value = FrameSample.append(samples.value, frame.copy(width = size.first,
                                    height = size.second, refreshHz = view.display?.refreshRate), StatisticsMetric.Graph in stats)
                            }
                            onDispose { subscription.close() }
                        }
                        var placement by remember(active, stats.placement) { mutableStateOf(
                            if (settings.desktop.rememberOverlays) controller.desktopOverlays(request.container).statistics ?: stats.placement
                            else stats.placement) }
                        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(insets).padding(6.dp)) {
                            EdgeDock(placement, { next ->
                                placement = next
                                if (settings.desktop.rememberOverlays) controller.rememberDesktopOverlays(request.container,
                                    controller.desktopOverlays(request.container).copy(statistics = next))
                            }) { modifier -> FrameStatisticsOverlay(stats, samples, modifier, allowBlur = true) }
                        }
                    }
                    if (!closed && !pip) DesktopStartupStatus(active?.log, active == null || id !in active.presented,
                        settings.desktop.showLaunchLog)
                }
            }
        }
    }

    override fun onStart() { super.onStart(); activityStarted = true }

    override fun onStop() { activityStarted = false; super.onStop() }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("session", request.session)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = keyboard.dispatch(event) || super.dispatchKeyEvent(event)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) keyboard.clearPressed()
        FocusedWorkspaceKeyboard.focus(keyboard, hasFocus)
        if (windowId > 0) session?.focus(windowId, hasFocus)
    }

    override fun onDestroy() {
        session?.focus(windowId, false)
        if (isFinishing) session?.closeWindow(windowId)
        if (bound) unbindService(connection)
        super.onDestroy()
    }
}

private fun AppWindowSession.children(id: Int) = buildList {
    fun append(parent: Int) {
        for (window in windows.values.sortedBy { it.id }) if (window.parent == parent) {
            add(window)
            append(window.id)
        }
    }
    append(id)
}
