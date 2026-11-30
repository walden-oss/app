package local.workspace.terminal

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.Rect
import android.text.InputType
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import local.workspace.R
import local.workspace.tr

@Composable
internal fun TerminalPane(terminal: TerminalBuffer) {
    val revision by terminal.revision.collectAsState()
    val border = MaterialTheme.colorScheme.primary.toArgb()
    key(terminal) {
        AndroidView(factory = { TerminalView(it, terminal) }, modifier = Modifier.fillMaxWidth().height(340.dp),
            update = { it.update(revision, border) })
    }
}

internal class TerminalView(context: Context, private val terminal: TerminalBuffer) : View(context) {
    private val cells = IntArray(TerminalBuffer.header + TerminalBuffer.rows * TerminalBuffer.columns * TerminalBuffer.fields)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val fill = Paint()
    private val glyph = StringBuilder(8)
    private var currentRevision = -1
    private var ring = 0
    private var offset = 0
    private var scrollY = 0f
    private var scrollX = 0f
    private val padding = 13 * resources.displayMetrics.density
    private val ime = context.getSystemService(InputMethodManager::class.java)
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true
        override fun onSingleTapUp(event: MotionEvent): Boolean {
            if (terminal.interactive) {
                requestFocus()
                if (resources.configuration.keyboard == android.content.res.Configuration.KEYBOARD_NOKEYS)
                    ime.showSoftInput(this@TerminalView, 0)
            }
            return performClick()
        }
        override fun onScroll(first: MotionEvent?, current: MotionEvent, dx: Float, dy: Float): Boolean {
            scrollY -= dy
            val line = rowHeight()
            val steps = (scrollY / line).toInt()
            if (steps != 0) {
                offset = (offset + steps).coerceIn(0, cells[2])
                scrollY -= steps * line
            }
            scrollX = (scrollX + dx).coerceIn(0f, maxOf(0f, text.measureText("M") * TerminalBuffer.columns - width + padding * 2))
            invalidate()
            return true
        }
    })

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        contentDescription = tr(R.string.workspace_terminal_accessibility_label)
    }

    fun update(revision: Int, border: Int) {
        if (currentRevision != revision || ring != border) {
            ring = border
            currentRevision = revision
            if (!terminal.interactive && hasFocus()) clearFocus()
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

    override fun onTouchEvent(event: MotionEvent) = gestures.onTouchEvent(event)
    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (hasFocus() && terminal.key(event)) {
            if (offset != 0) { offset = 0; invalidate() }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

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
                if (hasFocus()) repeat(beforeLength.coerceIn(0, 100)) { terminal.text("\u007f") }
                return true
            }
        }
    }

    private fun rowHeight() = ((height - padding * 2) / TerminalBuffer.rows).coerceAtLeast(1f)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        terminal.snapshot(offset, cells)
        val rowHeight = rowHeight()
        text.textSize = rowHeight * .82f
        val cellWidth = text.measureText("M")
        val ascent = text.ascent()
        val baseline = padding + (rowHeight - text.descent() + ascent) / 2 - ascent
        val radius = padding * 1.3f
        fill.style = Paint.Style.FILL
        fill.color = 0xff13161f.toInt()
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, fill)
        canvas.save()
        canvas.clipRect(padding, padding, width - padding, height - padding)
        for (row in 0 until TerminalBuffer.rows) {
            val top = padding + row * rowHeight
            for (column in 0 until TerminalBuffer.columns) {
                val x = padding + column * cellWidth - scrollX
                if (x + cellWidth * 2 < 0 || x > width) continue
                val i = TerminalBuffer.header + (row * TerminalBuffer.columns + column) * TerminalBuffer.fields
                fill.color = cells[i + 7]
                if (fill.color != 0xff13161f.toInt())
                    canvas.drawRect(x, top, x + cellWidth, top + rowHeight, fill)
                val flags = cells[i + 8]
                if (cells[i] > 0 && flags and 16 == 0) {
                    glyph.setLength(0)
                    for (index in i until i + 6) {
                        val cp = cells[index]
                        if (cp <= 0 || !Character.isValidCodePoint(cp)) break
                        glyph.appendCodePoint(cp)
                    }
                    text.color = cells[i + 6]
                    text.isFakeBoldText = flags and 1 != 0
                    text.isUnderlineText = flags and 2 != 0
                    text.textSkewX = if (flags and 4 != 0) -.2f else 0f
                    text.isStrikeThruText = flags and 8 != 0
                    canvas.drawText(glyph, 0, glyph.length, x, baseline + row * rowHeight, text)
                }
                if (hasFocus() && row == cells[0] && column == cells[1]) {
                    fill.color = ring
                    canvas.drawRect(x, top + rowHeight - 2f, x + cellWidth, top + rowHeight, fill)
                }
            }
        }
        canvas.restore()
        if (hasFocus()) {
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = 2 * resources.displayMetrics.density
            fill.color = ring
            val inset = fill.strokeWidth / 2
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, fill)
        }
    }
}
