package com.w57736e.walden.display

import android.content.Context
import android.content.res.Configuration
import android.text.InputType
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import com.w57736e.walden.input.DesktopKeys
import com.w57736e.walden.input.HardwareInputRouter
import com.w57736e.walden.input.KeyboardLayout
import com.w57736e.walden.input.PointerGestures
import com.w57736e.walden.input.isDirectionalKey
import com.w57736e.walden.model.PointerAxes
import com.w57736e.walden.model.Settings
import com.w57736e.walden.model.TouchMode

internal abstract class WaylandInputView(context: Context, settings: Settings, touchMode: TouchMode,
    private val keyboard: HardwareInputRouter, private val input: DesktopInputPort, protected val windowId: Int = 0,
    toggleControls: (() -> Unit)? = null, private val canPan: () -> Boolean = { false },
    private val movePixels: (Float, Float) -> Unit = { _, _ -> },
) : SurfaceView(context) {
    protected abstract val host: DesktopSurface
    protected open val keyboardWindowId get() = windowId
    protected open val inputSize get() = width to height
    private var options = settings.desktop

    protected fun cancelInput() {
        gestures.cancel()
        event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
    }

    private fun event(type: Int, action: Int, code: Int, x: Double, y: Double) = host.event(type, action, code, x, y,
        if (type == DesktopSurface.KEY) keyboardWindowId else windowId)
    private fun edit(bytes: ByteArray, preedit: Boolean) = host.editText(bytes, preedit, keyboardWindowId)

    private var panning = false
    private var panX = 0f
    private var panY = 0f
    private val scrollDirection get() = if (options.invertScroll) -1 else 1
    private var shortcutsEnabled = true
    private var pointerX = Float.NaN
    private var pointerY = Float.NaN
    private var buttons = 0
    private var contactButton = 272
    private val keys = DesktopKeys(settings) { action, code ->
        event(DesktopSurface.KEY, action, code, 0.0, 0.0)
    }
    private var keyListener: AutoCloseable? = null
    private var touch = touchMode
    private var gestureWindow = windowId
    internal fun pointAt(x: Float, y: Float): Int {
        sendMotion(x, y, DesktopSurface.POINTER, 0, 0)
        return windowId
    }
    protected open fun moveGesture(x: Float, y: Float): Int = pointAt(x, y)
    protected open fun hideGestureCursor() {}
    private fun gestureEvent(type: Int, action: Int, code: Int, x: Double = 0.0, y: Double = 0.0) =
        host.event(type, action, code, x, y, gestureWindow)
    private val gestures = PointerGestures(this, touch == TouchMode.Trackpad,
        options.pointerSpeed / 100f, options.tapToMove,
        move = { x, y -> gestureWindow = moveGesture(x, y) },
        button = { code, down -> gestureEvent(DesktopSurface.BUTTON, if (down) 0 else 1, code) },
        scroll = { x, y -> gestureEvent(DesktopSurface.AXIS, 0, 1,
            x.toDouble() * scrollDirection, y.toDouble() * scrollDirection) },
        endScroll = { gestureEvent(DesktopSurface.AXIS_STOP, 0, 0) },
        toggleToolbar = toggleControls,
    )

    fun applyInput(settings: Settings) {
        options = settings.desktop
        keys.settings = settings
        gestures.speed = options.pointerSpeed / 100f
        gestures.tapToMove = options.tapToMove
        setTouchMode(settings.touch)
    }

    private fun stylusMouse(event: MotionEvent) = options.stylusAsMouse &&
        (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS || event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER)

    fun emulatesPointer(event: MotionEvent) = (touch == TouchMode.Pointer || touch == TouchMode.Trackpad) &&
        !event.isFromSource(InputDevice.SOURCE_MOUSE) && !stylusMouse(event)

    fun setTouchMode(mode: TouchMode) {
        if (touch == mode) return
        gestures.changeMode(mode == TouchMode.Trackpad)
        gestureEvent(DesktopSurface.CANCEL, 0, 0)
        hideGestureCursor()
        panning = false
        touch = mode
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
        input.send = { action, code -> event(DesktopSurface.KEY, action, code, 0.0, 0.0) }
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
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            if (hasPointerCapture()) releasePointerCapture()
            hideGestureCursor()
            keys.clear()
            gestures.cancel()
            event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
        }
    }

    private fun motion(event: MotionEvent, index: Int, type: Int, action: Int, code: Int = 0) {
        sendMotion(event.getX(index), event.getY(index), type, action, code)
    }

    private fun sendMotion(x: Float, y: Float, type: Int, action: Int, code: Int) {
        val (w, h) = inputSize
        event(type, action, code,
            x.toDouble() * w / width.coerceAtLeast(1),
            y.toDouble() * h / height.coerceAtLeast(1))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (canPan() && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 3 &&
            event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
            gestures.cancel()
            event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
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
        val stylus = stylusMouse(event)
        val mouse = event.isFromSource(InputDevice.SOURCE_MOUSE) || stylus
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            shortcutsEnabled = true
            if (!hasFocus()) requestFocus()
        }
        if (touch == TouchMode.Disabled && !mouse)
            return false
        if (!mouse && (touch == TouchMode.Pointer || touch == TouchMode.Trackpad))
            return gestures.handle(event)
        hideGestureCursor()
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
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
            event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
            buttons = 0
        }
    }

    fun toggleIme(manual: Boolean): Boolean {
        return setImeVisible(rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) != true, manual)
    }

    fun setImeVisible(visible: Boolean, manual: Boolean = false): Boolean {
        val manager = context.getSystemService(InputMethodManager::class.java)
        if (!manual && !options.keyboardWithHardware && resources.configuration.keyboard != Configuration.KEYBOARD_NOKEYS)
            return false
        return if (!visible) {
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
                if (input.modifiers.isEmpty()) edit(text?.toString().orEmpty().toByteArray(), true)
                return true
            }

            override fun finishComposingText(): Boolean {
                edit(byteArrayOf(), true)
                return true
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (!hasWindowFocus()) return false
                val committed = text?.toString().orEmpty()
                if (committed.isEmpty()) return true
                val chord = input.modifiers.isNotEmpty() && committed.length == 1 && committed[0] in ' '..'~'
                if (!chord) {
                    input.clearModifiers()
                    if (edit(committed.toByteArray(), false)) return true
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
        event(DesktopSurface.AXIS, 0, 0, -10.0 * scrollDirection * event.getAxisValue(MotionEvent.AXIS_HSCROLL),
            -10.0 * scrollDirection * event.getAxisValue(MotionEvent.AXIS_VSCROLL))
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        hideGestureCursor()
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
