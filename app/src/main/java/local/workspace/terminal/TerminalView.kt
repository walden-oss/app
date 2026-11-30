package local.workspace.terminal

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.Rect
import android.graphics.Path
import android.graphics.RectF
import android.text.InputType
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import local.workspace.R
import local.workspace.tr
import local.workspace.model.TerminalPalette
import local.workspace.ui.LocalTerminalTypeface
import local.workspace.ui.LocalTerminalPalette

@Composable
internal fun TerminalPane(terminal: TerminalBuffer, replay: ByteArray? = null) {
    val revision by terminal.revision.collectAsState()
    val colors = MaterialTheme.colorScheme
    val focusColor = colors.primary.toArgb()
    val typeface = LocalTerminalTypeface.current
    val palette = LocalTerminalPalette.current
    var captureChange by remember(terminal) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(captureChange) {
        if (captureChange != null) {
            delay(800)
            captureChange = null
        }
    }
    key(terminal) {
        Box {
            AndroidView(factory = { TerminalView(it, terminal, replay) { captureChange = it } },
                modifier = Modifier.fillMaxWidth().height(340.dp), update = { it.update(revision, focusColor, typeface, palette) })
            captureChange?.let { captured ->
                Surface(Modifier.align(Alignment.TopEnd).padding(8.dp), RoundedCornerShape(12.dp),
                    color = if (captured) colors.primaryContainer else colors.surfaceContainerHigh) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        val ink = if (captured) colors.onPrimaryContainer else colors.onSurface
                        Canvas(Modifier.size(16.dp)) {
                            drawRoundRect(ink, Offset(0f, size.height * .18f), Size(size.width, size.height * .66f),
                                CornerRadius(2.dp.toPx()), style = Stroke(1.dp.toPx()))
                            for (row in 0..1) for (col in 0..3) {
                                val center = Offset(size.width * (.2f + col * .2f), size.height * (.36f + row * .17f))
                                drawCircle(ink, .7.dp.toPx(), center)
                            }
                            drawLine(ink, Offset(size.width * .32f, size.height * .68f),
                                Offset(size.width * .68f, size.height * .68f), 1.dp.toPx(), StrokeCap.Round)
                        }
                        Text(tr(if (captured) R.string.terminal_keyboard_captured else R.string.terminal_keyboard_released),
                            color = ink, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
internal fun TerminalHistory(log: String) {
    val history = remember(log) { TerminalBuffer {}.apply { finish() } }
    val replay = remember(log) {
        // Shell transcripts contain CRLF. Launcher diagnostics sometimes use LF alone.
        log.replace("\r\n", "\n").replace("\n", "\r\n").encodeToByteArray()
    }
    DisposableEffect(history) { onDispose(history::close) }
    TerminalPane(history, replay)
}

internal class TerminalView(context: Context, private val terminal: TerminalBuffer, private val replay: ByteArray?,
    private val capture: (Boolean) -> Unit,
) : View(context) {
    private var columns = TerminalBuffer.initialColumns
    private fun grid() = IntArray(TerminalBuffer.header + TerminalBuffer.rows * columns * TerminalBuffer.fields)
    private var cells = grid()
    private var capturing = false
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyph = StringBuilder(8)
    private var currentRevision = -1
    private var focusColor = 0
    private var offset = 0
    private var scrollRemainder = 0f
    private var palette = TerminalPalette.Classic
    private val scroller = OverScroller(context)
    private val outline = Path()
    private val padding = 13 * resources.displayMetrics.density
    private val ime = context.getSystemService(InputMethodManager::class.java)
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean {
            scroller.forceFinished(true)
            scrollRemainder = 0f
            return true
        }
        override fun onSingleTapUp(event: MotionEvent): Boolean {
            if (terminal.interactive) {
                requestFocus()
                if (resources.configuration.keyboard == android.content.res.Configuration.KEYBOARD_NOKEYS)
                    ime.showSoftInput(this@TerminalView, 0)
            }
            return performClick()
        }
        override fun onScroll(first: MotionEvent?, current: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scrollByPixels(-dy)) return true
            parent.requestDisallowInterceptTouchEvent(false)
            return false
        }

        override fun onFling(first: MotionEvent?, current: MotionEvent, vx: Float, vy: Float): Boolean {
            val max = (cells[2] * rowHeight()).toInt()
            if (max <= 0 || offset == 0 && vy < 0 || offset == cells[2] && vy > 0) return false
            scroller.fling(0, (offset * rowHeight() + scrollRemainder).toInt(), 0, vy.toInt(), 0, 0, 0, max)
            postInvalidateOnAnimation()
            return true
        }
    })

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        contentDescription = tr(R.string.workspace_terminal_accessibility_label)
    }

    fun update(revision: Int, color: Int, typeface: Typeface, palette: TerminalPalette) {
        if (this.palette != palette) {
            this.palette = palette
            terminal.updatePalette(palette)
            invalidate()
        }
        if (text.typeface != typeface) {
            text.typeface = typeface
            measureGrid(width, height)
            invalidate()
        }
        if (currentRevision != revision || focusColor != color) {
            focusColor = color
            currentRevision = revision
            if (!terminal.interactive && hasFocus()) {
                ime.hideSoftInputFromWindow(windowToken, 0)
                clearFocus()
            }
            isFocusableInTouchMode = terminal.interactive
            isFocusable = terminal.interactive
            updateCapture()
            invalidate()
        }
    }

    fun clearWhenOutside(event: MotionEvent) {
        val bounds = Rect()
        if (!getGlobalVisibleRect(bounds) || !bounds.contains(event.rawX.toInt(), event.rawY.toInt())) {
            ime.hideSoftInputFromWindow(windowToken, 0)
            clearFocus()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && cells[2] > 0)
            parent.requestDisallowInterceptTouchEvent(true)
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)
            parent.requestDisallowInterceptTouchEvent(false)
        return true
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
            setScrollPosition(scroller.currY.toFloat())
            postInvalidateOnAnimation()
        }
    }
    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        updateCapture()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        updateCapture()
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(event)
        scroller.forceFinished(true)
        return scrollByPixels(event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 3 * rowHeight())
    }

    fun dispatchTerminalKey(event: KeyEvent): Boolean {
        if (!hasFocus() || !terminal.key(event)) return false
        scroller.forceFinished(true)
        setScrollPosition(0f)
        return true
    }

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        val hasPriority = keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT ||
            event.flags and KeyEvent.FLAG_SOFT_KEYBOARD == 0 && terminal.priorityKey(event)
        return hasPriority && dispatchTerminalKey(event) || super.onKeyPreIme(keyCode, event)
    }

    override fun dispatchKeyEvent(event: KeyEvent) =
        dispatchTerminalKey(event) || super.dispatchKeyEvent(event)

    override fun onCheckIsTextEditor() = terminal.interactive

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (hasFocus() && text != null) terminal.text(text)
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (hasFocus()) terminal.deleteBeforeCursor(beforeLength.coerceIn(0, 100))
                return true
            }
        }
    }

    private fun updateCapture() {
        val current = hasFocus() && hasWindowFocus() && terminal.interactive
        if (current != capturing) {
            capturing = current
            capture(current)
        }
        invalidate()
    }

    private fun rowHeight() = ((height - padding * 2) / TerminalBuffer.rows).coerceAtLeast(1f)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val radius = padding * 1.3f
        outline.rewind()
        outline.addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, Path.Direction.CW)
        measureGrid(w, h)
    }

    private fun measureGrid(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        text.textSize = rowHeight() * .82f
        text.isFakeBoldText = false
        text.textSkewX = 0f
        val measured = ((w - padding * 2) / text.measureText("M")).toInt().coerceIn(1, 512)
        if (measured != columns) {
            columns = measured
            cells = grid()
        }
        if (replay == null || measured != cells[4]) {
            terminal.resize(columns, replay)
            offset = 0
        }
    }

    private fun color(value: Int) = when (value) {
        0 -> cells[8]
        1 -> cells[7]
        else -> value
    }

    private fun drawScreenBackground(canvas: Canvas, cellWidth: Float, rowHeight: Float) {
        val rows = TerminalBuffer.rows
        for (row in 0 until rows) {
            val top = padding + row * rowHeight
            val bottom = top + rowHeight
            fun bg(column: Int) = color(cells[TerminalBuffer.header + (row * columns + column) * TerminalBuffer.fields + 7])
            fill.color = bg(0)
            canvas.drawRect(0f, top, padding, bottom, fill)
            val right = padding + columns * cellWidth
            fill.color = bg(columns - 1)
            canvas.drawRect(right, top, width.toFloat(), bottom, fill)
            if (row != 0 && row != rows - 1) continue
            for (column in 0 until columns) {
                val left = if (column == 0) 0f else padding + column * cellWidth
                val end = if (column == columns - 1) width.toFloat() else padding + (column + 1) * cellWidth
                fill.color = bg(column)
                if (row == 0) canvas.drawRect(left, 0f, end, top, fill)
                if (row == rows - 1) canvas.drawRect(left, bottom, end, height.toFloat(), fill)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        terminal.snapshot(offset, cells)
        if (cells[4] != columns) return
        if (offset > cells[2]) setScrollPosition(cells[2] * rowHeight())
        val rowHeight = rowHeight()
        text.isFakeBoldText = false
        text.textSkewX = 0f
        val cellWidth = text.measureText("M")
        val ascent = text.ascent()
        val baseline = padding + (rowHeight - text.descent() + ascent) / 2 - ascent
        val radius = padding * 1.3f
        fill.style = Paint.Style.FILL
        fill.color = cells[8]
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, fill)
        val cursorPhase = android.os.SystemClock.uptimeMillis() % 1000
        val blink = capturing && cells[0] >= 0 && cells[6] != 0
        if (blink) postInvalidateDelayed(500 - cursorPhase % 500)
        canvas.save()
        if (cells[10] != 0) {
            canvas.clipPath(outline)
            drawScreenBackground(canvas, cellWidth, rowHeight)
        }
        canvas.clipRect(padding, padding, width - padding, height - padding)
        for (row in 0 until TerminalBuffer.rows) {
            val top = padding + row * rowHeight
            for (column in 0 until columns) {
                val x = padding + column * cellWidth
                if (x + cellWidth * 2 < 0 || x > width) continue
                val i = TerminalBuffer.header + (row * columns + column) * TerminalBuffer.fields
                val cursor = capturing && row == cells[0] && column == cells[1] && (!blink || cursorPhase < 500)
                val cellBackground = color(cells[i + 7])
                val block = cursor && cells[5] == 1
                fill.color = if (block) cells[9] else cellBackground
                val span = cellWidth * cells[i + 9].coerceAtLeast(1)
                if (fill.color != cells[8])
                    canvas.drawRect(x, top, x + span, top + rowHeight, fill)
                val flags = cells[i + 8]
                if (cells[i] > 0 && flags and 16 == 0) {
                    glyph.setLength(0)
                    for (index in i until i + 6) {
                        val cp = cells[index]
                        if (cp <= 0 || !Character.isValidCodePoint(cp)) break
                        glyph.appendCodePoint(cp)
                    }
                    text.color = if (block) cellBackground else color(cells[i + 6])
                    text.isFakeBoldText = flags and 1 != 0
                    text.isUnderlineText = flags and 2 != 0
                    text.textSkewX = if (flags and 4 != 0) -.2f else 0f
                    text.isStrikeThruText = flags and 8 != 0
                    canvas.drawText(glyph, 0, glyph.length, x, baseline + row * rowHeight, text)
                }
                if (cursor && !block) {
                    fill.color = cells[9]
                    val stroke = 2 * resources.displayMetrics.density
                    if (cells[5] == 2) canvas.drawRect(x, top + rowHeight - stroke, x + cellWidth, top + rowHeight, fill)
                    else canvas.drawRect(x, top, x + stroke, top + rowHeight, fill)
                }
            }
        }
        canvas.restore()
        if (capturing) {
            fill.color = focusColor
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = 2 * resources.displayMetrics.density
            val inset = fill.strokeWidth / 2
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, fill)
        }
    }
}
