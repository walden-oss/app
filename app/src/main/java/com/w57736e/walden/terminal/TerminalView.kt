package com.w57736e.walden.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import android.text.InputType
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.key
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.w57736e.walden.R
import com.w57736e.walden.input.isDirectionalKey
import com.w57736e.walden.model.Appearance
import com.w57736e.walden.model.TerminalChord
import com.w57736e.walden.model.TerminalPalette
import com.w57736e.walden.tr

internal class TerminalView(context: Context, private val terminal: TerminalBuffer,
    private val zoom: (Int, Boolean) -> Unit,
    private val touchModifiers: (Int) -> Unit,
    private val clipboardQuery: (Int) -> Unit,
    private val capture: (Boolean) -> Unit,
) : View(context) {
    private var columns = TerminalBuffer.initialColumns
    private var rows = TerminalBuffer.initialRows
    private var cellWidth = 1f
    private var cells = IntArray(TerminalBuffer.header)
    var surface: TerminalGpuSurface? = null
    private var canvasRenderer: TerminalCanvas? = null
    fun clearCanvasCache() {
        if (canvasRenderer == null) return
        canvasRenderer = null
        terminal.clearCanvas()
    }
    private var observeOutput: Job? = null
    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    private var interactive = terminal.interactive
    private var capturing = false
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private var focusColor = 0
    private var offset = 0
    private var scrollRemainder = 0f
    private var palette = TerminalPalette.Classic
    private val scroller = OverScroller(context)
    private var previousFlingY = 0
    private var lineSerial: Int? = null
    private var cursorUpdates = 0
    private var lastAnchor: CursorAnchorInfo? = null
    private val observePosition = ViewTreeObserver.OnPreDrawListener { updateCutout(); reportCursor(); true }
    private var padding = (terminalPaddingDp * resources.displayMetrics.density).roundToInt().toFloat()
    private var fullscreen = false
    private var avoidCutout = false
    private var cutout = Insets.NONE
    private val windowLocation = IntArray(2)
    private val textLeft get() = padding + cutout.left
    private val textRight get() = padding + cutout.right
    private val textTop get() = padding + cutout.top
    private val textBottom get() = padding + cutout.bottom
    private var roundCorners = true
    private var touchKeyInset = 0
    private var autoKeyboard = false
    private var nextKeyModifiers = 0
    private var modifiedKey: Pair<Int, Int>? = null
    private var composingText = ""
    private val cornerRadius get() = if (roundCorners) padding * 1.3f else 0f
    private val ime = context.getSystemService(InputMethodManager::class.java)
    private var sizeSp = 14
    private var pinching = false
    private var mouseSelection = false
    private var mouseDownX = 0f
    private var mouseDownY = 0f
    private var dismissingSelection = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val selection = TerminalSelection(this, terminal, ::selectionViewport,
        scroll = { lines -> scrollByPixels(lines * rowHeight()) },
        paste = { value ->
            if (terminal.interactive && requestFocus()) {
                finishComposition()
                terminal.paste(value)
                setScrollPosition(0f)
            }
        })
    private var pinchInitialSize = sizeSp
    private var pinchSize = sizeSp.toFloat()
    private val scaling = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean = pinching

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val factor = detector.scaleFactor
            if (!factor.isFinite() || factor <= 0f) return false
            val range = Appearance.TerminalTextSizes
            val previous = pinchSize.roundToInt()
            pinchSize = (pinchSize * factor).coerceIn(range.first.toFloat(), range.last.toFloat())
            val next = pinchSize.roundToInt()
            if (previous != next) zoom(next, false)
            return true
        }
    }).apply {
        isQuickScaleEnabled = false
        isStylusScaleEnabled = false
    }

    private var focusedOnTouchDown = false
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean {
            focusedOnTouchDown = hasFocus()
            scroller.forceFinished(true)
            return true
        }
        override fun onSingleTapUp(event: MotionEvent): Boolean {
            if (dismissingSelection) return performClick()
            if (event.metaState and KeyEvent.META_CTRL_ON != 0 && openLink(event)) return true
            if (terminal.interactive) {
                val sent = focusedOnTouchDown && hasFocus() && offset == 0 && sendClick(event)
                if (!sent) {
                    requestFocus()
                    if (autoKeyboard && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN))
                        showKeyboard()
                }
            }
            return performClick()
        }
        override fun onLongPress(event: MotionEvent) {
            if (!event.isFromSource(InputDevice.SOURCE_MOUSE) &&
                selection.start(event.x, event.y, word = true, hyperlink = linkAt(event))) {
                parent.requestDisallowInterceptTouchEvent(true)
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        }
        override fun onScroll(first: MotionEvent?, current: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scrollByPixels(-dy)) return true
            parent.requestDisallowInterceptTouchEvent(false)
            return false
        }

        override fun onFling(first: MotionEvent?, current: MotionEvent, vx: Float, vy: Float): Boolean {
            val max = (cells[2] * rowHeight()).toInt()
            if (max <= 0 || offset == 0 && vy < 0 || offset == cells[2] && vy > 0) return false
            previousFlingY = (offset * rowHeight() + scrollRemainder).toInt()
            scroller.fling(0, previousFlingY, 0, vy.toInt(), 0, 0, 0, max)
            postInvalidateOnAnimation()
            return true
        }
    }).apply { setOnDoubleTapListener(null) }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        contentDescription = tr(R.string.workspace_terminal_accessibility_label)
    }

    fun update(color: Int, typeface: Typeface, palette: TerminalPalette, textSize: Float,
               sizeSp: Int, fullscreen: Boolean, roundCorners: Boolean, keyInset: Int, autoKeyboard: Boolean,
               contentPadding: Float, avoidCutout: Boolean) {
        this.sizeSp = sizeSp
        this.autoKeyboard = autoKeyboard
        val viewportChanged = this.fullscreen != fullscreen
        if (viewportChanged) {
            selection.clear()
            this.fullscreen = fullscreen
            if (!fullscreen && hasFocus()) {
                isFocusable = false
                clearFocus()
            }
        }
        val pixelPadding = contentPadding.roundToInt().toFloat()
        val paddingChanged = padding != pixelPadding
        padding = pixelPadding
        if (this.roundCorners != roundCorners || paddingChanged) {
            this.roundCorners = roundCorners
            invalidate()
        }
        if (this.palette != palette) {
            this.palette = palette
            terminal.updatePalette(palette)
            invalidate()
        }
        if (text.typeface != typeface || text.textSize != textSize || touchKeyInset != keyInset || paddingChanged) {
            text.typeface = typeface
            text.textSize = textSize
            touchKeyInset = keyInset
            if (keyInset == 0) setTouchModifiers(0)
            measureGrid(width, height)
            invalidate()
        }
        if (focusColor != color || viewportChanged) {
            focusColor = color
            if (!terminal.interactive && hasFocus()) {
                ime.hideSoftInputFromWindow(windowToken, 0)
                clearFocus()
            }
            isFocusableInTouchMode = terminal.interactive
            isFocusable = terminal.interactive
            updateCapture()
            invalidate()
        }
        this.avoidCutout = avoidCutout
        updateCutout()
        if (viewportChanged) focusFullscreen()
    }

    private fun focusFullscreen() {
        if (!fullscreen || !terminal.interactive || hasFocus()) return
        post { if (fullscreen && terminal.interactive && isAttachedToWindow) requestFocus() }
    }

    private fun linkAt(event: MotionEvent): Uri? {
        val x = event.x - textLeft
        val y = event.y - textTop
        if (x < 0 || y < 0) return null
        val value = terminal.linkAt(offset, (y / rowHeight()).toInt(), (x / cellWidth).toInt()) ?: return null
        val uri = Uri.parse(value)
        return uri.takeIf { it.scheme?.lowercase() in setOf("http", "https") && !it.host.isNullOrBlank() }
    }

    private fun openLink(event: MotionEvent): Boolean {
        val uri = linkAt(event) ?: return false
        return runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        }.isSuccess
    }

    private fun sendClick(event: MotionEvent): Boolean {
        val x = event.x - textLeft
        val y = event.y - textTop
        if (x < 0f || y < 0f) return false
        val row = (y / rowHeight()).toInt()
        val column = (x / cellWidth).toInt()
        val meta = event.metaState
        val modifiers = (if (meta and KeyEvent.META_SHIFT_ON != 0) 1 else 0) or
            (if (meta and KeyEvent.META_ALT_ON != 0) 2 else 0) or
            (if (meta and KeyEvent.META_CTRL_ON != 0) 4 else 0)
        return terminal.click(row, column, modifiers)
    }

    fun clearWhenOutside(event: MotionEvent) {
        if (fullscreen) return
        val bounds = Rect()
        if (!getGlobalVisibleRect(bounds) || !bounds.contains(event.rawX.toInt(), event.rawY.toInt())) {
            selection.clear()
            ime.hideSoftInputFromWindow(windowToken, 0)
            clearFocus()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            pinching = false
            scroller.forceFinished(true)
            dismissingSelection = selection.active
            if (selection.grabHandle(event.x, event.y)) {
                parent.requestDisallowInterceptTouchEvent(true)
                return true
            }
            selection.clear()
            mouseSelection = event.isFromSource(InputDevice.SOURCE_MOUSE) &&
                event.isButtonPressed(MotionEvent.BUTTON_PRIMARY) && selectionViewport().contains(event.x, event.y)
            mouseDownX = event.x
            mouseDownY = event.y
            if (cells[2] > 0 || mouseSelection) parent.requestDisallowInterceptTouchEvent(true)
        }

        if (event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
            if (!pinching && action == MotionEvent.ACTION_POINTER_DOWN &&
                (0 until event.pointerCount).count { event.getToolType(it) == MotionEvent.TOOL_TYPE_FINGER } >= 2) {
                // The scale gesture owns all remaining events until the last finger lifts.
                pinching = true
                selection.clear()
                pinchInitialSize = sizeSp
                pinchSize = sizeSp.toFloat()
                scroller.forceFinished(true)
                parent.requestDisallowInterceptTouchEvent(true)
                cancelGesture(event)
            }
            scaling.onTouchEvent(event)
        }

        if (!pinching) {
            if (mouseSelection && action == MotionEvent.ACTION_MOVE && !selection.dragging &&
                (kotlin.math.abs(event.x - mouseDownX) > touchSlop || kotlin.math.abs(event.y - mouseDownY) > touchSlop) &&
                selection.start(mouseDownX, mouseDownY, word = false)) cancelGesture(event)
            if (selection.dragging) {
                when (action) {
                    MotionEvent.ACTION_MOVE -> selection.move(event.x, event.y)
                    MotionEvent.ACTION_UP -> {
                        cancelGesture(event)
                        selection.release()
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        cancelGesture(event)
                        selection.clear()
                    }
                }
            } else gestures.onTouchEvent(event)
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            mouseSelection = false
            if (pinching && pinchSize.roundToInt() != pinchInitialSize) {
                if (action == MotionEvent.ACTION_CANCEL) zoom(pinchInitialSize, false)
                else zoom(pinchSize.roundToInt(), true)
            }
            pinching = false
            parent.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    private fun cancelGesture(event: MotionEvent) {
        val cancelled = MotionEvent.obtain(event)
        cancelled.action = MotionEvent.ACTION_CANCEL
        gestures.onTouchEvent(cancelled)
        cancelled.recycle()
    }

    private fun scrollByPixels(distance: Float): Boolean {
        if (cells[2] == 0 || distance == 0f ||
            distance < 0 && offset == 0 || distance > 0 && offset == cells[2]) return false
        val line = rowHeight()
        val position = (offset * line + scrollRemainder + distance).coerceIn(0f, cells[2] * line)
        setScrollPosition(position)
        return true
    }

    private fun setScrollPosition(position: Float) {
        val line = rowHeight()
        val previous = offset
        offset = (position / line).toInt().coerceIn(0, cells[2])
        scrollRemainder = position - offset * line
        if (previous != offset) invalidate()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val currentY = scroller.currY
            scrollByPixels((currentY - previousFlingY).toFloat())
            previousFlingY = currentY
            postInvalidateOnAnimation()
        }
    }
    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) {
            selection.clear()
            setTouchModifiers(0)
            modifiedKey = null
            finishComposition()
        }
        updateCapture()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) focusFullscreen()
        updateCapture()
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(event)
        scroller.forceFinished(true)
        return scrollByPixels(event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 3 * rowHeight())
    }

    fun dispatchTerminalKey(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK || !hasFocus()) return false
        val previous = modifiedKey?.takeIf { it.first == event.keyCode }
        val extra = previous?.second ?: if (event.action == KeyEvent.ACTION_DOWN && !KeyEvent.isModifierKey(event.keyCode))
            nextKeyModifiers else 0
        val key = if (extra == 0) event else KeyEvent(event.downTime, event.eventTime, event.action, event.keyCode,
            event.repeatCount, event.metaState or extra, event.deviceId, event.scanCode, event.flags, event.source)
        if (!terminal.key(key)) return false
        if (event.action == KeyEvent.ACTION_DOWN) selection.clear()
        if (extra != 0 && event.action == KeyEvent.ACTION_DOWN && previous == null) {
            modifiedKey = event.keyCode to extra
            setTouchModifiers(0)
        } else if (previous != null && event.action == KeyEvent.ACTION_UP) modifiedKey = null
        scroller.forceFinished(true)
        setScrollPosition(0f)
        return true
    }

    private fun setTouchModifiers(value: Int) {
        if (value == nextKeyModifiers) return
        nextKeyModifiers = value
        touchModifiers(value)
    }

    fun applyShortcut(chord: TerminalChord) {
        if (!terminal.interactive || !requestFocus()) return
        val code = chord.key
        if (composingText.isNotEmpty()) {
            if (code == KeyEvent.KEYCODE_ESCAPE) composingText = "" else finishComposition()
            if (ime.isActive(this)) ime.restartInput(this)
        }
        if (code != null) {
            tapTouchKey(code, chord.modifiers)
        } else {
            val mask = chord.modifiers
            setTouchModifiers(if (nextKeyModifiers and mask == mask) nextKeyModifiers and mask.inv()
                else nextKeyModifiers or mask)
        }
    }

    fun toggleKeyboard() {
        if (!terminal.interactive || !requestFocus()) return
        if (rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true)
            ime.hideSoftInputFromWindow(windowToken, 0)
        else showKeyboard()
    }

    private fun showKeyboard() {
        post {
            if (isAttachedToWindow && hasFocus()) {
                val controller = windowInsetsController
                if (controller != null) controller.show(android.view.WindowInsets.Type.ime())
                else ime.showSoftInput(this, 0)
            }
        }
    }

    private fun tapTouchKey(code: Int, meta: Int) {
        if (!terminal.interactive || !hasFocus()) return
        val now = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            dispatchTerminalKey(KeyEvent(now, now, action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD,
                0, KeyEvent.FLAG_SOFT_KEYBOARD, InputDevice.SOURCE_KEYBOARD))
        }
    }

    private fun commitImeText(text: CharSequence) {
        if (text.isEmpty()) return
        if (nextKeyModifiers != 0 && text.length == 1 && text[0] in ' '..'~') {
            val down = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(charArrayOf(text[0]))
                ?.firstOrNull { it.action == KeyEvent.ACTION_DOWN && !KeyEvent.isModifierKey(it.keyCode) }
            if (down != null) {
                tapTouchKey(down.keyCode, down.metaState)
                return
            }
        }
        setTouchModifiers(0)
        terminal.text(text)
    }

    private fun finishComposition() {
        if (composingText.isEmpty()) return
        val text = composingText
        composingText = ""
        commitImeText(text)
    }

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        val hasPriority = isDirectionalKey(keyCode) ||
            event.flags and KeyEvent.FLAG_SOFT_KEYBOARD == 0 && terminal.priorityKey(event)
        return hasPriority && dispatchTerminalKey(event) || super.onKeyPreIme(keyCode, event)
    }

    override fun dispatchKeyEvent(event: KeyEvent) =
        dispatchTerminalKey(event) || super.dispatchKeyEvent(event)

    override fun onCheckIsTextEditor() = terminal.interactive

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        cursorUpdates = 0
        lastAnchor = null
        return object : BaseInputConnection(this, false) {
            override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean {
                cursorUpdates = cursorUpdateMode
                lastAnchor = null
                postInvalidateOnAnimation()
                return true
            }

            override fun requestCursorUpdates(cursorUpdateMode: Int, cursorUpdateFilter: Int): Boolean {
                if (cursorUpdateFilter != 0 &&
                    cursorUpdateFilter and InputConnection.CURSOR_UPDATE_FILTER_INSERTION_MARKER == 0) return false
                return requestCursorUpdates(cursorUpdateMode)
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                composingText = ""
                if (hasFocus() && text != null) commitImeText(text)
                return true
            }

            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (hasFocus()) composingText = text?.toString().orEmpty()
                return true
            }

            override fun finishComposingText(): Boolean {
                if (hasFocus()) finishComposition()
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (hasFocus()) {
                    val before = beforeLength.coerceIn(0, 100)
                    val removed = minOf(before, composingText.length)
                    composingText = composingText.dropLast(removed)
                    terminal.deleteBeforeCursor(before - removed)
                }
                return true
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(observePosition)
        observeOutput = CoroutineScope(Dispatchers.Main.immediate).launch {
            terminal.revision.collect {
                if (interactive != terminal.interactive) {
                    interactive = terminal.interactive
                    if (!interactive && hasFocus()) {
                        ime.hideSoftInputFromWindow(windowToken, 0)
                        clearFocus()
                    }
                    isFocusableInTouchMode = interactive
                    isFocusable = interactive
                    updateCapture()
                }
                terminal.takeClipboard()?.let { (text, query) ->
                    val foreground = capturing && terminal.interactive
                    if (text != null && foreground)
                        clipboard?.setPrimaryClip(ClipData.newPlainText("", text))
                    if (query != 0) {
                        if (foreground && clipboard != null) clipboardQuery(query)
                        else terminal.replyToClipboard(query, null)
                    }
                }
                postInvalidateOnAnimation()
            }
        }
        focusFullscreen()
    }

    override fun onDetachedFromWindow() {
        selection.clear()
        viewTreeObserver.removeOnPreDrawListener(observePosition)
        observeOutput?.cancel()
        observeOutput = null
        cursorUpdates = 0
        lastAnchor = null
        composingText = ""
        clearCanvasCache()
        super.onDetachedFromWindow()
    }

    private fun reportCursor() {
        if (!capturing || cursorUpdates == 0 || width == 0 || height == 0 || !ime.isActive(this)) return
        val matrix = Matrix()
        transformMatrixToGlobal(matrix)
        val origin = floatArrayOf(0f, 0f)
        matrix.mapPoints(origin)
        val screen = IntArray(2)
        getLocationOnScreen(screen)
        matrix.postTranslate(screen[0] - origin[0], screen[1] - origin[1])
        val builder = CursorAnchorInfo.Builder().setMatrix(matrix)
        if (cells[0] >= 0 && offset == 0) {
            val rowHeight = rowHeight()
            val top = textTop + cells[0] * rowHeight
            val x = textLeft + cells[1] * cellWidth
            val baseline = top + (rowHeight - text.ascent() - text.descent()) / 2
            val clip = Rect()
            val visible = getLocalVisibleRect(clip) && x >= clip.left && x < clip.right &&
                top < clip.bottom && top + rowHeight > clip.top
            val flags = if (visible) CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION else CursorAnchorInfo.FLAG_HAS_INVISIBLE_REGION
            builder.setInsertionMarkerLocation(x, top, baseline, top + rowHeight, flags)
        }
        val info = builder.build()
        if (lastAnchor != info) {
            ime.updateCursorAnchorInfo(this, info)
            lastAnchor = info
        }
        if (cells[4] == columns && cells[3] == rows) cursorUpdates = cursorUpdates and InputConnection.CURSOR_UPDATE_IMMEDIATE.inv()
    }

    private fun updateCapture() {
        val current = hasFocus() && hasWindowFocus() && terminal.interactive
        if (current != capturing) {
            capturing = current
            capture(current)
        }
        invalidate()
    }

    private fun updateCutout() {
        val safe = if (avoidCutout) rootWindowInsets?.getInsets(WindowInsets.Type.displayCutout()) else null
        val next = if (safe == null || safe == Insets.NONE) Insets.NONE else {
            getLocationInWindow(windowLocation)
            val x = windowLocation[0]
            val y = windowLocation[1]
            Insets.of((safe.left - x).coerceAtLeast(0), (safe.top - y).coerceAtLeast(0),
                (x + width + safe.right - rootView.width).coerceAtLeast(0),
                (y + height + safe.bottom - rootView.height).coerceAtLeast(0))
        }
        if (next != cutout) {
            cutout = next
            measureGrid(width, height)
            invalidate()
        }
    }

    private fun rowHeight() = terminalLineHeight(text)

    private fun selectionViewport(): SelectionViewport {
        val alternate = cells[10] != 0
        val origin = if (alternate) 0 else cells[11]
        return SelectionViewport(textLeft, textTop, cellWidth, rowHeight(), columns, rows,
            origin - offset, origin - cells[2], origin + rows - 1, alternate, height - touchKeyInset - textBottom)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        measureGrid(w, h)
    }

    private fun measureGrid(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        text.isFakeBoldText = false
        text.textSkewX = 0f
        cellWidth = ceil(text.measureText("M")).coerceAtLeast(1f)
        val measuredColumns = ((w - textLeft - textRight) / cellWidth).toInt().coerceIn(1, 512)
        val measuredRows = ((h - touchKeyInset - textTop - textBottom) / rowHeight()).toInt().coerceIn(1, terminalMaxRows)
        if (measuredColumns != columns || measuredRows != rows) {
            selection.clear()
            columns = measuredColumns
            rows = measuredRows
        }
        terminal.cellGeometry(cellWidth.roundToInt(), rowHeight().roundToInt())
        if (terminal.resize(rows, columns)) lineSerial = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Read only the header on the GPU path. Rows and image pixels remain in native snapshots.
        terminal.snapshot(offset, cells)
        if (cells[4] != columns || cells[3] != rows) return
        val currentSerial = cells[11]
        val change = lineSerial?.let { currentSerial - it } ?: 0
        lineSerial = currentSerial
        if (offset > 0 || scrollRemainder > 0f || selection.active && change > 0) {
            val anchored = (offset + change).coerceIn(0, cells[2])
            if (anchored != offset) {
                offset = anchored
                if (anchored == 0 || anchored == cells[2]) scrollRemainder = 0f
                terminal.snapshot(offset, cells)
            }
        }
        reportCursor()
        val rowHeight = rowHeight()
        text.isFakeBoldText = false
        text.textSkewX = 0f
        val ascent = text.ascent()
        val cellBaseline = (rowHeight - text.descent() - ascent) / 2
        val radius = cornerRadius
        val stroke = 2 * resources.displayMetrics.density
        val blink = capturing && cells[0] >= 0 && cells[6] != 0
        val cursorPhase = if (blink) SystemClock.uptimeMillis() % 1000 else 0L
        if (blink) postInvalidateDelayed(500 - cursorPhase % 500)
        val cursorVisible = capturing && (!blink || cursorPhase < 500)
        val selected = selection.visible()
        val selectionColor = (focusColor and 0xffffff) or 0x66000000
        val gpu = if (canvas.isHardwareAccelerated) surface else null
        val status = gpu?.drawStatus() ?: -1
        if (gpu != null && status >= 0) {
            clearCanvasCache()
            gpu.draw(terminal, offset, cells, width, height, text.typeface ?: Typeface.MONOSPACE, text.textSize,
                textLeft, textTop, width - textRight, height - touchKeyInset - textBottom,
                cellWidth, rowHeight, cellBaseline, radius, stroke, focusColor, cursorVisible, capturing && !fullscreen,
                selected, selectionColor)
            if (status == 0) {
                // The View occludes the old buffer until the texture has latched a frame at the new size.
                fill.color = cells[8]
                canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, fill)
                postInvalidateOnAnimation()
            } else if (selected != null) selection.drawHandles(canvas, focusColor)
            return
        }
        val renderer = canvasRenderer ?: TerminalCanvas().also { canvasRenderer = it }
        renderer.draw(canvas, terminal, offset, cells, text, width, height,
            textLeft, textTop, width - textRight, height - touchKeyInset - textBottom,
            cellWidth, rowHeight, cellBaseline, radius, stroke, focusColor, cursorVisible, capturing && !fullscreen)
        if (selected != null) {
            selection.drawHighlight(canvas, selected, selectionColor)
            selection.drawHandles(canvas, focusColor)
        }
    }
}
