package com.w57736e.walden.display

import com.w57736e.walden.R
import com.w57736e.walden.tr

import android.view.SurfaceHolder
import android.view.KeyEvent
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.viewinterop.AndroidView
import com.w57736e.walden.model.TouchMode
import com.w57736e.walden.model.DisplayPath
import com.w57736e.walden.model.DesktopPresentation
import com.w57736e.walden.model.DesktopOrientation
import com.w57736e.walden.runtime.DesktopSession
import com.w57736e.walden.input.KeyboardLayout
import com.w57736e.walden.input.LocalHardwareInputRouter
import com.w57736e.walden.model.TerminalChord
import com.w57736e.walden.model.TerminalModifier
import kotlin.concurrent.thread

internal class DesktopInputPort {
    var send: ((Int, Int) -> Unit)? = null
    var releaseCapture: (() -> Boolean)? = null
    var toggleIme: ((Boolean) -> Boolean)? = null
    var modifiers by mutableStateOf(emptySet<Int>())
        private set

    fun applyShortcut(chord: TerminalChord) {
        val selected = shortcutModifiers(chord)
        if (chord.key == null) {
            modifiers = if (modifiers.containsAll(selected)) modifiers - selected.toSet() else modifiers + selected
        } else {
            val key = KeyboardLayout.byAndroid[chord.key]?.code ?: return
            tap(*(selected + key).toIntArray())
        }
    }

    fun isShortcutLatched(chord: TerminalChord) = chord.key == null && modifiers.containsAll(shortcutModifiers(chord))

    private fun shortcutModifiers(chord: TerminalChord) = TerminalModifier.entries
        .filter { chord.modifiers and it.mask != 0 }.map {
            when (it) {
                TerminalModifier.Ctrl -> 29
                TerminalModifier.Alt -> 56
                TerminalModifier.Shift -> 42
                TerminalModifier.Super -> 125
            }
        }

    fun clearModifiers() { if (modifiers.isNotEmpty()) modifiers = emptySet() }

    fun tap(vararg codes: Int) {
        val output = send ?: return
        val chord = modifiers + codes.toList()
        clearModifiers()
        for (code in chord) output(0, code)
        for (code in chord.reversed()) output(1, code)
    }

    fun sendImeKeys(events: Array<KeyEvent>) {
        val output = send ?: return
        val held = modifiers
        clearModifiers()
        for (code in held) output(0, code)
        for (event in events) KeyboardLayout.byAndroid[event.keyCode]?.let {
            if (it.code !in held) output(event.action, it.code)
        }
        for (code in held.reversed()) output(1, code)
    }
}

@Composable
internal fun DesktopOutput(session: DesktopSession, input: DesktopInputPort, onToolbarToggle: () -> Unit,
    orientation: DesktopOrientation, touchMode: TouchMode,
    collectStats: Boolean, trackLow: Boolean, onStats: (FrameStatistics) -> Unit, onReady: () -> Unit,
    onFirstFrame: () -> Unit, onEnd: (String) -> Unit) {
    val settings = session.settings
    val geometry = desktopGeometry(settings, orientation)
    val guestSize = geometry.resolve(settings)
    if (settings.display == DisplayPath.Headless) {
        val view = LocalView.current
        DisposableEffect(session) {
            val stopped = java.util.concurrent.atomic.AtomicBoolean()
            lateinit var host: DesktopSurface
            host = DesktopSurface({ view.post { if (!stopped.get()) onFirstFrame() } }) {
                view.post {
                    if (stopped.get()) host.event(DesktopSurface.STOP, 0, 0, 0.0, 0.0)
                    else onReady()
                }
            }
            val (width, height) = guestSize
            thread(name = "workspace-headless") {
                val result = host.run(null, session.socket.path, "", width, height, 0, 0, settings.refreshHz,
                    settings.frameCapHz, settings.buffers, false, true, session.keymap, session.frameLogInterval, session.guestUid, 0, outputScale = session.hostScale)
                view.post { if (!stopped.get()) onEnd(result) }
            }
            onDispose {
                stopped.set(true)
                host.event(DesktopSurface.STOP, 0, 0, 0.0, 0.0)
            }
        }
        return
    }
    OutputWindow(settings, orientation)
    val keyboard = LocalHardwareInputRouter.current
    val statsListener by rememberUpdatedState(onStats)
    val toggleControls by rememberUpdatedState(onToolbarToggle)
    val options = settings.desktop
    val insets = if (options.avoidCutout) Modifier.windowInsetsPadding(WindowInsets.displayCutout) else Modifier
    var viewport by remember(session) { mutableStateOf(IntSize.Zero) }
    var displaySize by remember(session) { mutableStateOf(guestSize) }
    var pan by remember(session) { mutableStateOf(Offset(.5f, .5f)) }
    val movePixels by rememberUpdatedState<(Float, Float) -> Unit> { dx, dy ->
        val overflowX = (displaySize.first - viewport.width).coerceAtLeast(1)
        val overflowY = (displaySize.second - viewport.height).coerceAtLeast(1)
        pan = Offset((pan.x - dx / overflowX).coerceIn(0f, 1f), (pan.y - dy / overflowY).coerceIn(0f, 1f))
    }
    val canPan by rememberUpdatedState(options.presentation == DesktopPresentation.Pixels &&
        (displaySize.first > viewport.width || displaySize.second > viewport.height))
    val presentSize = if (viewport.width > 0 && viewport.height > 0) geometry.resolve(settings, viewport) else guestSize
    Box(Modifier.fillMaxSize().background(Color.Black).then(insets), contentAlignment = Alignment.Center) {
      Layout(modifier = Modifier.fillMaxSize().onSizeChanged { viewport = it }.clipToBounds(), content = {
        AndroidView(factory = { context ->
        object : WaylandInputView(context, settings, touchMode, keyboard, input,
            toggleControls = if (options.controlsEnabled) { { toggleControls() } } else null,
            canPan = { canPan }, movePixels = { x, y -> movePixels(x, y) }) {
            override val inputSize get() = sentResolution.let { (w, h) ->
                (w * 100.0 / session.hostScale).toInt() to (h * 100.0 / session.hostScale).toInt()
            }
            private val ui = Handler(Looper.getMainLooper())
            private var running = false
            private var collectingStats = false
            private var trackingLow = false
            private var surfaceAvailable = false
            private var requestedResolution = presentSize
            private var resolution = presentSize
            private var sentResolution = presentSize
            private val resizeOutput = Runnable {
                resolution = requestedResolution
                if (displaySize != resolution) displaySize = resolution
                updateOutput()
            }
            override val host: DesktopSurface = DesktopSurface({ ui.post { if (isAttachedToWindow) onFirstFrame() } },
                onStats = { sample -> ui.post {
                    if (isAttachedToWindow && collectingStats)
                        statsListener(sample.copy(refreshHz = display?.refreshRate))
                } }) {
                ui.post {
                    if (isAttachedToWindow) {
                        updateOutput()
                        if (collectingStats) applyStatsSetting()
                        onReady()
                    } else hostStop()
                }
            }
            override fun onDetachedFromWindow() {
                super.onDetachedFromWindow()
                ui.removeCallbacks(resizeOutput)
                hostStop()
            }

            private fun hostStop() {
                host.event(DesktopSurface.STOP, 0, 0, 0.0, 0.0)
            }

            init {
                isFocusableInTouchMode = true
                requestFocus()
                setSurfaceLifecycle(SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT)
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        surfaceAvailable = true
                    }
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        updateOutput()
                    }
                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        surfaceAvailable = false
                        ui.removeCallbacks(resizeOutput)
                        updateOutput()
                    }
                })
            }

            fun setResolution(size: Pair<Int, Int>) {
                if (requestedResolution != size) {
                    requestedResolution = size
                    scheduleOutput()
                }
            }

            fun setStatsEnabled(enabled: Boolean, low: Boolean) {
                if (collectingStats == enabled && trackingLow == low) return
                collectingStats = enabled
                trackingLow = low
                applyStatsSetting()
            }

            private fun applyStatsSetting() = host.collectFrameStats(collectingStats, trackingLow)

            private fun scheduleOutput() {
                ui.removeCallbacks(resizeOutput)
                if (running) ui.postDelayed(resizeOutput, 120)
                else resizeOutput.run()
            }

            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                if (running && surfaceAvailable && w > 0 && h > 0) updateOutput()
            }

            private fun updateOutput() {
                val viewWidth = width
                val viewHeight = height
                val surface = holder.surface.takeIf { surfaceAvailable && it.isValid && viewWidth > 0 && viewHeight > 0 }
                val (renderWidth, renderHeight) = resolution
                if (surface != null && sentResolution != resolution) {
                    cancelInput()
                    sentResolution = resolution
                }
                if (running) {
                    host.updateOutput(surface, renderWidth, renderHeight, if (surface == null) 0 else viewWidth,
                        if (surface == null) 0 else viewHeight)
                } else if (surface != null) {
                    running = true
                    thread(name = "workspace-wayland") {
                        val result = try {
                            host.run(surface, session.socket.path, session.ahbSocket?.path.orEmpty(),
                                renderWidth, renderHeight, viewWidth, viewHeight, settings.refreshHz, settings.frameCapHz,
                                settings.buffers, settings.acquireFence, true, session.keymap, session.frameLogInterval, session.guestUid, settings.graphicsTuning.nativeFlags, outputScale = session.hostScale)
                        } catch (error: Exception) {
                            error.localizedMessage ?: tr(R.string.text_wayland_session_failed)
                        }
                        ui.post { if (isAttachedToWindow) onEnd(result) }
                    }
                }
            }


        }
        }, update = {
            it.setResolution(presentSize)
            it.setTouchMode(touchMode)
            it.setStatsEnabled(collectStats, collectStats && trackLow)
        })
      }) { children, constraints ->
          val window = IntSize(constraints.maxWidth, constraints.maxHeight)
          val placement = DesktopPlacement.resolve(window, displaySize, options.presentation, pan)
          val surface = children.single().measure(Constraints.fixed(placement.size.width, placement.size.height))
          layout(window.width, window.height) { surface.place(placement.origin.x, placement.origin.y) }
      }
    }
}
