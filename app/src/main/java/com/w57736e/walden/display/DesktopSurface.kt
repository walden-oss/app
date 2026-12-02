package com.w57736e.walden.display

import com.w57736e.walden.R
import com.w57736e.walden.tr

import android.view.MotionEvent
import android.view.InputDevice
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.KeyEvent
import android.view.KeyCharacterMap
import android.text.InputType
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.annotation.Keep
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.viewinterop.AndroidView
import com.w57736e.walden.model.TouchMode
import com.w57736e.walden.model.DisplayPath
import com.w57736e.walden.model.DesktopPresentation
import com.w57736e.walden.model.DesktopOrientation
import com.w57736e.walden.model.PointerAxes
import com.w57736e.walden.runtime.DesktopSession
import com.w57736e.walden.input.DesktopKeys
import com.w57736e.walden.input.KeyboardLayout
import com.w57736e.walden.input.LocalHardwareInputRouter
import com.w57736e.walden.input.isDirectionalKey
import com.w57736e.walden.input.PointerGestures
import com.w57736e.walden.model.TerminalChord
import com.w57736e.walden.model.TerminalModifier
import kotlin.concurrent.thread

private class DesktopSurface(private val onFirstFrame: () -> Unit,
    private val onStats: (FrameStatistics) -> Unit = {}, private val onReady: () -> Unit) {
    init { System.loadLibrary("walden") }
    @Keep fun ready() = onReady()
    @Keep fun firstFrame() = onFirstFrame()
    @Keep fun frameStats(fps: Float, low: Float, shm: Int, ahb: Int, superseded: Int, cost: Float, width: Int, height: Int) =
        onStats(FrameStatistics(fps, low, shm, ahb, superseded, cost, width, height, null))
    private val frameHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    @Keep fun requestVsync(sequence: Long) {
        frameHandler.post {
            android.view.Choreographer.getInstance().postVsyncCallback { frame ->
                val timeline = frame.preferredFrameTimeline
                vsync(sequence, frame.frameTimeNanos, timeline.vsyncId, timeline.deadlineNanos)
            }
        }
    }

    private external fun vsync(sequence: Long, frameTime: Long, vsyncId: Long, deadline: Long)
    external fun run(surface: Surface?, socket: String, ahb: String, width: Int, height: Int, viewWidth: Int, viewHeight: Int, hz: Int,
        cap: Int, buffers: Int, acquire: Boolean, fullscreen: Boolean, keymap: String, statsSeconds: Int, guestUid: Int, graphicsOptions: Int): String
    external fun updateOutput(surface: Surface?, width: Int, height: Int, viewWidth: Int, viewHeight: Int)
    external fun event(type: Int, action: Int, code: Int, x: Double, y: Double)
    external fun editText(utf8: ByteArray, preedit: Boolean): Boolean
    external fun collectFrameStats(enabled: Boolean, trackLow: Boolean)

    companion object {
        const val STOP = 0
        const val KEY = 1
        const val POINTER = 2
        const val BUTTON = 3
        const val TOUCH = 4
        const val AXIS = 5
        const val CANCEL = 6
        const val AXIS_STOP = 7
    }
}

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
                    settings.frameCapHz, settings.buffers, false, true, session.keymap, session.frameLogInterval, session.guestUid, 0)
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
        object : SurfaceView(context) {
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
            private var panning = false
            private var panX = 0f
            private var panY = 0f
            private val scrollDirection = if (options.invertScroll) -1 else 1
            private var shortcutsEnabled = true
            private var pointerX = Float.NaN
            private var pointerY = Float.NaN
            private var buttons = 0
            private var contactButton = 272
            private val host: DesktopSurface = DesktopSurface({ ui.post { if (isAttachedToWindow) onFirstFrame() } },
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
            private val keys = DesktopKeys(settings) { action, code ->
                host.event(DesktopSurface.KEY, action, code, 0.0, 0.0)
            }
            private var keyListener: AutoCloseable? = null
            private var touch = touchMode
            private val gestures = PointerGestures(this, touch == TouchMode.Trackpad,
                options.pointerSpeed / 100f, options.tapToMove,
                move = { x, y -> sendMotion(x, y, DesktopSurface.POINTER, 0, 0) },
                button = { code, down -> host.event(DesktopSurface.BUTTON, if (down) 0 else 1, code, 0.0, 0.0) },
                scroll = { x, y -> host.event(DesktopSurface.AXIS, 0, 1,
                    x.toDouble() * scrollDirection, y.toDouble() * scrollDirection) },
                endScroll = { host.event(DesktopSurface.AXIS_STOP, 0, 0, 0.0, 0.0) },
                toggleToolbar = if (options.controlsEnabled) { { toggleControls() } } else null,
            )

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

            fun setTouchMode(mode: TouchMode) {
                if (touch == mode) return
                gestures.changeMode(mode == TouchMode.Trackpad)
                host.event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
                panning = false
                touch = mode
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
                    gestures.cancel()
                    host.event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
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
                                settings.buffers, settings.acquireFence, true, session.keymap, session.frameLogInterval, session.guestUid, settings.graphicsTuning.nativeFlags)
                        } catch (error: Exception) {
                            error.localizedMessage ?: tr(R.string.text_wayland_session_failed)
                        }
                        ui.post { if (isAttachedToWindow) onEnd(result) }
                    }
                }
            }

            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                keyListener = keyboard.listen(throughAccessibility = true, accessibilityEnabled = { shortcutsEnabled }) { stroke ->
                    if (stroke.androidCode == KeyEvent.KEYCODE_ESCAPE && stroke.down && stroke.repeat == 0) {
                        if (hasPointerCapture()) releasePointerCapture()
                        if (options.pauseShortcutsWithEsc) shortcutsEnabled = false
                    }
                    keys.handle(stroke)
                }
                input.send = { action, code -> host.event(DesktopSurface.KEY, action, code, 0.0, 0.0) }
                input.releaseCapture = {
                    hasPointerCapture().also { if (it) releasePointerCapture() }
                }
                input.toggleIme = { manual -> toggleIme(manual) }
            }

            override fun onDetachedFromWindow() {
                keyListener?.close()
                keyListener = null
                input.send = null
                input.releaseCapture = null
                input.toggleIme = null
                input.clearModifiers()
                keys.clear()
                gestures.cancel()
                ui.removeCallbacks(resizeOutput)
                hostStop()
                super.onDetachedFromWindow()
            }

            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (!hasWindowFocus) {
                    if (hasPointerCapture()) releasePointerCapture()
                    keys.clear()
                    gestures.cancel()
                    host.event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
                }
            }

            private fun motion(event: MotionEvent, index: Int, type: Int, action: Int, code: Int = 0) {
                sendMotion(event.getX(index), event.getY(index), type, action, code)
            }

            private fun sendMotion(x: Float, y: Float, type: Int, action: Int, code: Int) {
                val (w, h) = sentResolution
                host.event(type, action, code,
                    x.toDouble() * w / width.coerceAtLeast(1),
                    y.toDouble() * h / height.coerceAtLeast(1))
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (canPan && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 3 &&
                    event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
                    gestures.cancel()
                    host.event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
                    panning = true
                    panX = event.rawX
                    panY = event.rawY
                }
                if (panning) {
                    if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount == 3) {
                        movePixels(event.rawX - panX, event.rawY - panY)
                        panX = event.rawX
                        panY = event.rawY
                    }
                    if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)
                        panning = false
                    return true
                }
                val stylus = options.stylusAsMouse && (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS ||
                    event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER)
                val mouse = event.isFromSource(InputDevice.SOURCE_MOUSE) || stylus
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    shortcutsEnabled = true
                    if (!hasFocus()) requestFocus()
                }
                if (touch == TouchMode.Disabled && !mouse)
                    return false
                if (!mouse && (touch == TouchMode.Pointer || touch == TouchMode.Trackpad))
                    return gestures.handle(event)
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    host.event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
                    return true
                }
                val idx = event.actionIndex
                if (!mouse) {
                    if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                        for (index in 0 until event.pointerCount)
                            motion(event, index, DesktopSurface.TOUCH, 2, event.getPointerId(index))
                    } else {
                        val up = event.actionMasked in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP)
                        motion(event, idx, DesktopSurface.TOUCH, if (up) 1 else 0, event.getPointerId(idx))
                    }
                } else if (event.pointerCount == 1) {
                    gestures.sync(event.x, event.y)
                    motion(event, idx, DesktopSurface.POINTER, 0)
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            contactButton = if (stylus && options.stylusBarrelClick &&
                                event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY != 0) 273 else 272
                            motion(event, idx, DesktopSurface.BUTTON, 0, contactButton)
                            if (event.isFromSource(InputDevice.SOURCE_MOUSE) && options.pointerCapture) {
                                pointerX = event.x
                                pointerY = event.y
                                buttons = event.buttonState
                                requestPointerCapture()
                            }
                        }
                        MotionEvent.ACTION_UP -> motion(event, idx, DesktopSurface.BUTTON, 1, contactButton)
                    }
                }
                return true
            }

            override fun onPointerCaptureChange(hasCapture: Boolean) {
                super.onPointerCaptureChange(hasCapture)
                if (!hasCapture && buttons != 0) {
                    host.event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
                    buttons = 0
                }
            }

            private fun toggleIme(manual: Boolean): Boolean {
                val manager = context.getSystemService(InputMethodManager::class.java)
                if (!manual && !options.keyboardWithHardware && resources.configuration.keyboard != Configuration.KEYBOARD_NOKEYS)
                    return false
                return if (rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true) {
                    manager.hideSoftInputFromWindow(windowToken, 0)
                    true
                } else {
                    requestFocus()
                    manager.showSoftInput(this, 0)
                    true
                }
            }

            override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
                if (isDirectionalKey(keyCode) && keyboard.dispatch(event)) return true
                return super.onKeyPreIme(keyCode, event)
            }

            override fun onCheckIsTextEditor() = true

            override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
                outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
                return object : BaseInputConnection(this, false) {
                    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                        if (input.modifiers.isEmpty()) host.editText(text?.toString().orEmpty().toByteArray(), true)
                        return true
                    }

                    override fun finishComposingText(): Boolean {
                        host.editText(byteArrayOf(), true)
                        return true
                    }

                    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                        if (!hasWindowFocus()) return false
                        val committed = text?.toString().orEmpty()
                        if (committed.isEmpty()) return true
                        val chord = input.modifiers.isNotEmpty() && committed.length == 1 && committed[0] in ' '..'~'
                        if (!chord) {
                            input.clearModifiers()
                            if (host.editText(committed.toByteArray(), false)) return true
                        }
                        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
                            .getEvents(committed.toCharArray()) ?: return false
                        input.sendImeKeys(events)
                        return true
                    }

                    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                        repeat(beforeLength.coerceIn(0, 80)) { input.tap(14) }
                        repeat(afterLength.coerceIn(0, 80)) { input.tap(111) }
                        return true
                    }
                }
            }

            override fun onCapturedPointerEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_SCROLL) {
                    wheel(event)
                    return true
                }
                val dx = event.x * options.pointerSpeed / 100f
                val dy = event.y * options.pointerSpeed / 100f
                pointerX = (pointerX + if (options.pointerAxes == PointerAxes.Swap) dy else dx).coerceIn(0f, width.toFloat())
                pointerY = (pointerY + when (options.pointerAxes) {
                    PointerAxes.Swap -> dx
                    PointerAxes.InvertY -> -dy
                    PointerAxes.Normal -> dy
                }).coerceIn(0f, height.toFloat())
                gestures.sync(pointerX, pointerY)
                sendMotion(pointerX, pointerY, DesktopSurface.POINTER, 0, 0)
                for ((mask, linux) in mouseButtons) {
                    if ((buttons xor event.buttonState) and mask != 0)
                        sendMotion(pointerX, pointerY, DesktopSurface.BUTTON, if (event.buttonState and mask != 0) 0 else 1, linux)
                }
                buttons = event.buttonState
                return true
            }

            private val mouseButtons = listOf(MotionEvent.BUTTON_PRIMARY to 272, MotionEvent.BUTTON_SECONDARY to 273,
                MotionEvent.BUTTON_TERTIARY to 274, MotionEvent.BUTTON_BACK to 275, MotionEvent.BUTTON_FORWARD to 276)

            private fun wheel(event: MotionEvent) {
                host.event(DesktopSurface.AXIS, 0, 0, -10.0 * scrollDirection * event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                    -10.0 * scrollDirection * event.getAxisValue(MotionEvent.AXIS_VSCROLL))
            }

            override fun onGenericMotionEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                        gestures.sync(event.x, event.y)
                        motion(event, 0, DesktopSurface.POINTER, 0)
                    }
                    MotionEvent.ACTION_SCROLL -> wheel(event)
                    MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                        val code = when (event.actionButton) {
                            MotionEvent.BUTTON_SECONDARY -> 273
                            MotionEvent.BUTTON_TERTIARY -> 274
                            MotionEvent.BUTTON_BACK -> 275
                            MotionEvent.BUTTON_FORWARD -> 276
                            else -> return super.onGenericMotionEvent(event)
                        }
                        motion(event, 0, DesktopSurface.BUTTON,
                            if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) 0 else 1, code)
                    }
                    else -> return super.onGenericMotionEvent(event)
                }
                return true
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
