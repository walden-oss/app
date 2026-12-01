package local.workspace.terminal

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.Rect
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.text.InputType
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.delay
import kotlin.math.ceil
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import local.workspace.input.isDirectionalKey
import local.workspace.R
import local.workspace.tr
import local.workspace.model.TerminalPalette
import local.workspace.ui.LocalTerminalTypeface
import local.workspace.ui.LocalTerminalPalette
import local.workspace.ui.LocalTerminalFontSize

private const val terminalPaddingDp = 13
private fun lineHeight(paint: Paint) = ceil(paint.fontSpacing).coerceAtLeast(1f)

@Composable
internal fun TerminalPane(
    terminal: TerminalBuffer,
    height: Dp = 340.dp,
    showProgress: Boolean = true,
    inlineRows: Int? = null,
    fullscreen: Boolean = false,
    toggleFullscreen: (() -> Unit)? = null,
) {
    val revision by terminal.revision.collectAsState()
    val focusColor = MaterialTheme.colorScheme.primary.toArgb()
    val typeface = LocalTerminalTypeface.current
    val palette = LocalTerminalPalette.current
    val density = LocalDensity.current
    val textSize = with(density) { LocalTerminalFontSize.current.toPx() }
    val inlineHeight = remember(inlineRows, height, typeface, textSize, density) {
        inlineRows?.let { count ->
            val paint = Paint().apply { this.typeface = typeface; this.textSize = textSize }
            with(density) { ceil(count * lineHeight(paint) + 2 * terminalPaddingDp.dp.toPx()).toDp() }
        } ?: height
    }
    var captureChange by remember(terminal) { mutableStateOf<Boolean?>(null) }
    var lastCapture by remember(terminal) { mutableStateOf(false) }
    LaunchedEffect(captureChange) {
        if (captureChange != null) {
            delay(800)
            captureChange = null
        }
    }
    key(terminal) {
        Column(if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (showProgress) TerminalProgress(terminal)
            val viewport = if (fullscreen) Modifier.weight(1f) else Modifier.height(inlineHeight)
            Box(viewport.fillMaxWidth()) {
                AndroidView(factory = { context ->
                    TerminalView(context, terminal) {
                        lastCapture = it
                        captureChange = it
                    }
                }, modifier = Modifier.matchParentSize(),
                    update = { it.update(revision, focusColor, typeface, palette, textSize, fullscreen) })
                if (!fullscreen && (toggleFullscreen != null || captureChange != null)) {
                    TerminalCornerAction(captureChange != null, lastCapture, toggleFullscreen,
                        Modifier.align(Alignment.TopEnd).padding(6.dp))
                }
            }
        }
    }
}

@Composable
private fun TerminalCornerAction(
    notice: Boolean, captured: Boolean, toggle: (() -> Unit)?, modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val alpha by animateFloatAsState(if (notice) 1f else .75f, tween(220), label = "terminal corner opacity")
    val background by animateColorAsState(when {
        notice && captured -> colors.primaryContainer
        else -> colors.surfaceContainerHigh
    }, tween(220), label = "terminal corner surface")
    val foreground by animateColorAsState(if (notice && captured) colors.onPrimaryContainer else colors.onSurface,
        tween(220), label = "terminal corner content")
    val content: @Composable () -> Unit = {
        Row(Modifier.heightIn(min = if (toggle == null) 34.dp else 40.dp),
            verticalAlignment = Alignment.CenterVertically) {
            AnimatedVisibility(notice,
                enter = expandHorizontally(expandFrom = Alignment.End, animationSpec = tween(180)) + fadeIn(tween(150)),
                exit = shrinkHorizontally(shrinkTowards = Alignment.End, animationSpec = tween(220)) + fadeOut(tween(150))) {
                Text(tr(if (captured) R.string.terminal_keyboard_captured else R.string.terminal_keyboard_released),
                    Modifier.clipToBounds().padding(start = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    maxLines = 1, overflow = TextOverflow.Clip, style = MaterialTheme.typography.labelMedium)
            }
            Box(Modifier.width(if (toggle == null) 36.dp else 40.dp), contentAlignment = Alignment.Center) {
                Crossfade(targetState = notice,
                    animationSpec = tween(100, delayMillis = if (notice) 0 else 120), label = "terminal corner glyph") { keyboard ->
                    if (keyboard) TerminalKeyboardGlyph(foreground, Modifier.size(18.dp))
                    else if (toggle != null) Icon(painterResource(R.drawable.ic_terminal_fullscreen),
                        contentDescription = null, Modifier.size(22.dp))
                }
            }
        }
    }
    val shape = RoundedCornerShape(14.dp)
    val translucent = modifier.graphicsLayer { this.alpha = alpha }
    if (toggle != null) {
        Surface(onClick = toggle,
            modifier = translucent.minimumInteractiveComponentSize().semantics { contentDescription = tr(R.string.terminal_enter_fullscreen) },
            shape = shape, color = background, contentColor = foreground, content = content)
    } else {
        Surface(translucent, shape = shape, color = background, contentColor = foreground, content = content)
    }
}

@Composable
private fun TerminalKeyboardGlyph(ink: Color, modifier: Modifier) {
    Canvas(modifier) {
        drawRoundRect(ink, Offset(0f, size.height * .18f), Size(size.width, size.height * .66f),
            CornerRadius(2.dp.toPx()), style = Stroke(1.dp.toPx()))
        for (row in 0..1) for (col in 0..3) {
            val center = Offset(size.width * (.2f + col * .2f), size.height * (.36f + row * .17f))
            drawCircle(ink, .7.dp.toPx(), center)
        }
        drawLine(ink, Offset(size.width * .32f, size.height * .68f),
            Offset(size.width * .68f, size.height * .68f), 1.dp.toPx(), StrokeCap.Round)
    }
}

@Composable
internal fun TerminalProgress(terminal: TerminalBuffer, indeterminateWhenIdle: Boolean = false) {
    val progress by terminal.progress.collectAsState()
    val status = progress shr 8
    if (status == 3 || (status == 0 && indeterminateWhenIdle)) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if (status != 0) {
        val color = when (status) {
            2 -> MaterialTheme.colorScheme.error
            4 -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.primary
        }
        LinearProgressIndicator(progress = { (progress and 255) / 100f }, modifier = Modifier.fillMaxWidth(), color = color)
    }
}

@Composable
internal fun rememberTerminalHistory(log: String?): TerminalBuffer? {
    if (log == null) return null
    val history = remember { TerminalBuffer(readOnly = true) {} }
    LaunchedEffect(log) { history.loadTranscript(log) }
    DisposableEffect(history) { onDispose(history::close) }
    return history
}

@Composable
internal fun TerminalHistory(log: String) {
    rememberTerminalHistory(log)?.let { TerminalPane(it) }
}

internal class TerminalView(context: Context, private val terminal: TerminalBuffer,
    private val capture: (Boolean) -> Unit,
) : View(context) {
    private var columns = TerminalBuffer.initialColumns
    private var rows = TerminalBuffer.initialRows
    private fun grid() = IntArray(TerminalBuffer.header + rows * columns * TerminalBuffer.fields)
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
    private var previousFlingY = 0
    private var lineSerial: Int? = null
    private var cursorUpdates = 0
    private var lastAnchor: CursorAnchorInfo? = null
    private val observePosition = ViewTreeObserver.OnPreDrawListener { reportCursor(); true }
    private val outline = Path()
    private val padding = terminalPaddingDp * resources.displayMetrics.density
    private var fullscreen = false
    private val cornerRadius get() = if (fullscreen) 0f else padding * 1.3f
    private val ime = context.getSystemService(InputMethodManager::class.java)
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean {
            scroller.forceFinished(true)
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
            previousFlingY = (offset * rowHeight() + scrollRemainder).toInt()
            scroller.fling(0, previousFlingY, 0, vy.toInt(), 0, 0, 0, max)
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

    fun update(revision: Int, color: Int, typeface: Typeface, palette: TerminalPalette, textSize: Float, fullscreen: Boolean) {
        val viewportChanged = this.fullscreen != fullscreen
        if (viewportChanged) {
            this.fullscreen = fullscreen
            if (!fullscreen && hasFocus()) {
                isFocusable = false
                clearFocus()
            }
            updateOutline(width, height)
            invalidate()
        }
        if (this.palette != palette) {
            this.palette = palette
            terminal.updatePalette(palette)
            invalidate()
        }
        if (text.typeface != typeface || text.textSize != textSize) {
            text.typeface = typeface
            text.textSize = textSize
            measureGrid(width, height)
            invalidate()
        }
        if (currentRevision != revision || focusColor != color || viewportChanged) {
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
        if (viewportChanged) focusFullscreen()
    }

    private fun focusFullscreen() {
        if (!fullscreen || !terminal.interactive || hasFocus()) return
        post { if (fullscreen && terminal.interactive && isAttachedToWindow) requestFocus() }
    }

    fun clearWhenOutside(event: MotionEvent) {
        if (fullscreen) return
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
            val currentY = scroller.currY
            scrollByPixels((currentY - previousFlingY).toFloat())
            previousFlingY = currentY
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
        if (hasWindowFocus) focusFullscreen()
        updateCapture()
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(event)
        scroller.forceFinished(true)
        return scrollByPixels(event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 3 * rowHeight())
    }

    fun dispatchTerminalKey(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK || !hasFocus() || !terminal.key(event)) return false
        scroller.forceFinished(true)
        setScrollPosition(0f)
        return true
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
                if (hasFocus() && text != null) terminal.text(text)
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (hasFocus()) terminal.deleteBeforeCursor(beforeLength.coerceIn(0, 100))
                return true
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(observePosition)
        focusFullscreen()
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(observePosition)
        cursorUpdates = 0
        lastAnchor = null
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
            val top = padding + cells[0] * rowHeight
            val x = padding + cells[1] * text.measureText("M")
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

    private fun rowHeight() = lineHeight(text)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateOutline(w, h)
        measureGrid(w, h)
    }

    private fun updateOutline(width: Int, height: Int) {
        outline.rewind()
        outline.addRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), cornerRadius, cornerRadius, Path.Direction.CW)
    }

    private fun measureGrid(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        text.isFakeBoldText = false
        text.textSkewX = 0f
        val measuredColumns = ((w - padding * 2) / text.measureText("M")).toInt().coerceIn(1, 512)
        val measuredRows = ((h - padding * 2) / rowHeight()).toInt().coerceIn(1, 128)
        if (measuredColumns != columns || measuredRows != rows) {
            columns = measuredColumns
            rows = measuredRows
            cells = grid()
        }
        if (terminal.resize(rows, columns)) lineSerial = null
    }

    private fun color(value: Int) = when (value) {
        0 -> cells[8]
        1 -> cells[7]
        else -> value
    }

    private fun drawScreenBackground(canvas: Canvas, cellWidth: Float, rowHeight: Float) {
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
        if (cells[4] != columns || cells[3] != rows) return
        val currentSerial = cells[11]
        val change = lineSerial?.let { currentSerial - it } ?: 0
        lineSerial = currentSerial
        if (offset > 0 || scrollRemainder > 0f) {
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
        val cellWidth = text.measureText("M")
        val ascent = text.ascent()
        val baseline = padding + (rowHeight - text.descent() + ascent) / 2 - ascent
        val radius = cornerRadius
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
        for (row in 0 until rows) {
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
        if (capturing && !fullscreen) {
            fill.color = focusColor
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = 2 * resources.displayMetrics.density
            val inset = fill.strokeWidth / 2
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, fill)
        }
    }
}
