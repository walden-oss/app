package com.w57736e.walden.launcher

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.display.FrameStatistics
import com.w57736e.walden.display.DesktopSurface
import com.w57736e.walden.display.WaylandWindow
import com.w57736e.walden.runtime.DesktopSession
import com.w57736e.walden.runtime.GuestLaunch
import com.w57736e.walden.runtime.GuestSessionRunner
import com.w57736e.walden.runtime.SessionTranscript
import com.w57736e.walden.store.SessionLogStore
import com.w57736e.walden.tr
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class AppGuest(val app: LauncherApp, val desktop: DesktopSession, val runner: GuestSessionRunner,
    val plan: GuestLaunch, val log: SessionTranscript)

internal class AppWindowSession(val request: WindowRequest, private val workspace: WorkspaceController,
    private val initialContent: android.util.Size, private val newWindow: (Int) -> Boolean, private val finished: (String?) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val log = SessionTranscript(scope, SessionLogStore.logLimit)
    val presented = androidx.compose.runtime.mutableStateSetOf<Int>()
    private val ready = CompletableDeferred<Unit>()
    @Volatile private var stopping = false
    @Volatile var foreground = false
    var guest by mutableStateOf<AppGuest?>(null)
        private set
    val windows = mutableStateMapOf<Int, WaylandWindow>()
    var editorWindow by mutableIntStateOf(0)
        private set
    var firstId by mutableIntStateOf(0)
        private set
    var ended by mutableStateOf(false)
        private set
    private val focused = mutableSetOf<Int>()
    private val pending = linkedSetOf<Int>()
    private class StatsListener(val low: Boolean, val update: (FrameStatistics) -> Unit)
    private val statsListeners = mutableSetOf<StatsListener>()

    fun observeStats(low: Boolean, update: (FrameStatistics) -> Unit): AutoCloseable {
        val listener = StatsListener(low, update)
        statsListeners.add(listener)
        host.collectFrameStats(true, statsListeners.any { it.low })
        return AutoCloseable {
            statsListeners.remove(listener)
            if (!ended) host.collectFrameStats(statsListeners.isNotEmpty(), statsListeners.any { it.low })
        }
    }

    val host: DesktopSurface = DesktopSurface({}, onStats = { sample ->
        main.post { statsListeners.forEach { it.update(sample) } }
    }, onWindow = { window -> main.post { changed(window) } },
        onEditor = { id -> main.post { editorWindow = id } },
        onPresented = { id -> main.post { if (id in windows) presented.add(id) } }) {
        ready.complete(Unit)
        if (stopping) stopHost()
    }

    private fun changed(window: WaylandWindow) {
        if (stopping || ended) return
        if (window.parent < 0) {
            val lastTop = windows.remove(window.id)?.parent == 0 && windows.values.none { it.parent == 0 }
            if (lastTop) main.postDelayed({
                if (!ended && windows.values.none { it.parent == 0 }) stop()
            }, 500)
            presented.remove(window.id)
            pending.remove(window.id)
            focus(window.id, false)
            return
        }
        val fresh = windows.put(window.id, window) == null
        if (fresh && window.parent == 0) {
            if (firstId == 0) firstId = window.id else if (!newWindow(window.id)) pending.add(window.id)
        }
    }

    fun focus(id: Int, active: Boolean) {
        if (active) focused.add(id) else focused.remove(id)
        foreground = focused.isNotEmpty()
        if (active) {
            pending.remove(id)
            pending.removeAll { newWindow(it) }
        }
        if (id > 0) host.event(DesktopSurface.FOCUS, if (active) 1 else 0, 0, 0.0, 0.0, id)
    }

    fun closeWindow(id: Int) {
        if (id == 0) stop() else host.event(DesktopSurface.CLOSE, 0, 0, 0.0, 0.0, id)
    }

    fun stop() {
        stopping = true
        guest?.runner?.stop()
        stopHost()
    }

    private fun stopHost(): Unit = host.event(DesktopSurface.STOP, 0, 0, 0.0, 0.0)

    fun start() {
        val started = System.currentTimeMillis()
        log.appendLine(tr(R.string.desktop_opening_entry, request.desktop))
        scope.launch {
            var failure: String? = null
            try {
                val app = withContext(Dispatchers.IO) {
                    workspace.prepareApp(request.container, request.action, request.desktop, request.withMangoHud, scope, log) { foreground }
                }
                guest = app
                if (!stopping) withContext(Dispatchers.IO) { run(app) }
            } catch (error: Exception) {
                if (!stopping) failure = error.localizedMessage ?: tr(R.string.text_wayland_session_failed)
            } finally {
                stopping = true
                guest?.let { app ->
                    withContext(Dispatchers.IO) {
                        failure?.let(app.log::appendLine)
                        workspace.archiveApp(app, started)
                        app.runner.close()
                        runCatching(app.desktop::close)
                    }
                }
                ended = true
                finished(failure)
                scope.cancel()
            }
        }
    }

    private suspend fun run(app: AppGuest) = coroutineScope {
        val desktop = app.desktop
        val settings = desktop.settings
        val server = async(Dispatchers.IO) {
            try {
                val result = host.run(null, desktop.socket.path, desktop.ahbSocket?.path.orEmpty(),
                    desktop.windowScale.raster(initialContent.width), desktop.windowScale.raster(initialContent.height),
                    0, 0, settings.refreshHz, settings.frameCapHz, settings.buffers,
                    settings.acquireFence, false, desktop.keymap, desktop.frameLogInterval,
                    desktop.guestUid, settings.graphicsTuning.nativeFlags, windowed = true, outputScale = desktop.outputScale)
                ready.completeExceptionally(IllegalStateException(result))
            } finally {
                ready.completeExceptionally(IllegalStateException(tr(R.string.text_wayland_session_failed)))
                app.runner.stop()
            }
        }
        try {
            ready.await()
            if (!stopping) {
                var reason: String? = null
                val exit = app.runner.run(app.plan, null, { !stopping && server.isActive }) { check ->
                    if (check.passed == false) {
                        reason = check.evidence ?: check.detail
                        app.log.appendLine(reason.orEmpty())
                    }
                }
                if (!stopping && (exit != 0 || firstId == 0)) error(reason ?: app.log.snapshot().trim().lineSequence()
                    .lastOrNull(String::isNotBlank) ?: tr(R.string.launcher_no_window))
            }
        } finally {
            stopHost()
            server.await()
        }
    }
}
