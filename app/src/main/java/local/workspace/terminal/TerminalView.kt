package local.workspace.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.Rect
import android.graphics.Matrix
import android.graphics.Insets
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.text.InputType
import android.view.GestureDetector
import android.view.InputDevice
import android.view.ScaleGestureDetector
import android.view.KeyEvent
import android.view.KeyCharacterMap
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ProgressIndicatorDefaults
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
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import local.workspace.input.isDirectionalKey
import local.workspace.R
import local.workspace.tr
import local.workspace.model.Appearance
import local.workspace.model.TerminalPalette
import local.workspace.model.TerminalChord
import local.workspace.model.TerminalShortcutPreferences
import local.workspace.ui.LocalTerminalTypeface
import local.workspace.ui.LocalTerminalPalette
import local.workspace.ui.LocalTerminalFontSize

private const val terminalPaddingDp = 13
private fun lineHeight(paint: Paint) = ceil(paint.fontSpacing).coerceAtLeast(1f)

internal fun estimateTerminalRows(height: Dp, typeface: Typeface, fontSize: TextUnit, density: Density): Int =
    with(density) {
        val paint = Paint().apply {
            this.typeface = typeface
            this.textSize = fontSize.toPx()
        }
        ((height.toPx() - 2 * terminalPaddingDp.dp.toPx()) / lineHeight(paint)).toInt().coerceIn(1, 128)
    }

@Composable
internal fun TerminalPane(
    terminal: TerminalBuffer,
    height: Dp = 340.dp,
    showProgress: Boolean = true,
    fullscreen: Boolean = false,
    toggleFullscreen: (() -> Unit)? = null,
    persistZoom: ((Int) -> Unit)? = null,
    roundCorners: Boolean = !fullscreen,
    onFocusChanged: ((Boolean) -> Unit)? = null,
    touchKeys: TerminalShortcutPreferences? = null,
    autoKeyboard: Boolean = false,
    avoidCutout: Boolean = false,
    contentPadding: Dp = if (fullscreen) 0.dp else terminalPaddingDp.dp,
) {
    val focusColor = MaterialTheme.colorScheme.primary.toArgb()
    val typeface = LocalTerminalTypeface.current
    val palette = LocalTerminalPalette.current
    val density = LocalDensity.current
    val baseSize = LocalTerminalFontSize.current.value.roundToInt()
    var temporarySize by remember(terminal, baseSize) { mutableStateOf<Int?>(null) }
    val zoomSave by rememberUpdatedState(persistZoom)
    val focusListener by rememberUpdatedState(onFocusChanged)
    val zoomChanged by rememberUpdatedState<(Int, Boolean) -> Unit>({ size, finished ->
        temporarySize = size.takeUnless { it == baseSize }
        if (finished && terminal.interactive) zoomSave?.invoke(size)
    })
    val sizeSp = temporarySize ?: baseSize
    val textSize = with(density) { sizeSp.sp.toPx() }
    var captureChange by remember(terminal) { mutableStateOf<Boolean?>(null) }
    var lastCapture by remember(terminal) { mutableStateOf(false) }
    val showTouchKeys = touchKeys != null && terminal.interactive
    var barHeightPx by remember(touchKeys?.density, density) {
        mutableStateOf(with(density) { touchKeys?.density?.barHeight?.roundToPx() ?: 0 })
    }
    var terminalView by remember(terminal) { mutableStateOf<TerminalView?>(null) }
    var clipboardQuery by remember(terminal) { mutableStateOf(0) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    fun reply(allow: Boolean) {
        val value = if (allow) runCatching { clipboard?.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull() else null
        terminal.replyToClipboard(clipboardQuery, value)
        clipboardQuery = 0
    }
    var touchMeta by remember(terminal) { mutableStateOf(0) }
    LaunchedEffect(captureChange) {
        if (captureChange != null) {
            delay(800)
            captureChange = null
        }
    }
    key(terminal) {
        Column(if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(if (fullscreen) 0.dp else 6.dp)) {
            if (showProgress) TerminalProgress(terminal, reserveSpace = fullscreen,
                trackColor = if (fullscreen) Color.Transparent else ProgressIndicatorDefaults.linearTrackColor)
            val viewport = if (fullscreen) Modifier.weight(1f) else Modifier.height(height)
            BoxWithConstraints(viewport.fillMaxWidth()) {
                AndroidView(factory = { owner ->
                    val view = TerminalView(owner, terminal, zoom = { size, finished -> zoomChanged(size, finished) },
                        touchModifiers = { touchMeta = it }, clipboardQuery = { mask ->
                            if (clipboardQuery == 0) clipboardQuery = mask else terminal.replyToClipboard(mask, null)
                        }) {
                        lastCapture = it
                        captureChange = it
                    }
                    terminalView = view
                    view.setOnFocusChangeListener { _, focused -> focusListener?.invoke(focused) }
                    TerminalViewport(owner, view)
                }, modifier = Modifier.matchParentSize(), onRelease = { host ->
                    if (terminalView === host.input) terminalView = null
                    if (clipboardQuery != 0) reply(false)
                }, update = { host ->
                    host.input.update(focusColor, typeface, palette, textSize, sizeSp, fullscreen, roundCorners,
                        if (showTouchKeys) barHeightPx else 0, autoKeyboard, with(density) { contentPadding.toPx() }, fullscreen && avoidCutout)
                })
                if (showTouchKeys) barHeightPx else 0, autoKeyboard, with(density) { contentPadding.toPx() }, fullscreen && avoidCutout) })
                if (showTouchKeys) TerminalTouchKeys(checkNotNull(touchKeys),
                    onKeyboard = { terminalView?.toggleKeyboard() },
                    onTap = { terminalView?.applyShortcut(it.tap) },
                    onHold = { it.hold?.let { chord -> terminalView?.applyShortcut(chord) } },
                    modifier = Modifier.align(Alignment.BottomCenter).zIndex(1f)
                        .heightIn(max = maxOf(touchKeys.density.barHeight, maxHeight * .4f).coerceAtMost(maxHeight))
                        .onSizeChanged { barHeightPx = it.height },
                    active = { it.tap.key == null && touchMeta and it.tap.modifiers == it.tap.modifiers },
                    enabled = terminalView != null)
                if (!fullscreen && (toggleFullscreen != null || captureChange != null)) {
                    TerminalCornerAction(captureChange != null, lastCapture, toggleFullscreen,
                        Modifier.align(Alignment.TopEnd).zIndex(2f).padding(6.dp))
                }
            }
        }
    }
    if (clipboardQuery != 0) AlertDialog(onDismissRequest = { reply(false) },
        title = { Text(tr(R.string.terminal_clipboard_access)) },
        text = { Text(tr(R.string.terminal_clipboard_request)) },
        confirmButton = { TextButton(onClick = { reply(true) }) { Text(tr(R.string.terminal_clipboard_allow)) } },
        dismissButton = { TextButton(onClick = { reply(false) }) { Text(tr(R.string.text_cancel)) } })

}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TerminalCornerAction(
    notice: Boolean, captured: Boolean, toggle: (() -> Unit)?, modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val alpha by animateFloatAsState(if (notice) 1f else .75f, motion.fastEffectsSpec(), label = "terminal corner opacity")
    val background by animateColorAsState(when {
        notice && captured -> colors.primaryContainer
        else -> colors.surfaceContainerHigh
    }, motion.fastEffectsSpec(), label = "terminal corner surface")
    val foreground by animateColorAsState(if (notice && captured) colors.onPrimaryContainer else colors.onSurface,
        motion.fastEffectsSpec(), label = "terminal corner content")
    val content: @Composable () -> Unit = {
        Row(Modifier.heightIn(min = if (toggle == null) 34.dp else 40.dp),
            verticalAlignment = Alignment.CenterVertically) {
            AnimatedVisibility(notice,
                enter = expandHorizontally(expandFrom = Alignment.End, animationSpec = motion.fastSpatialSpec()) + fadeIn(motion.fastEffectsSpec()),
                exit = shrinkHorizontally(shrinkTowards = Alignment.End, animationSpec = motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec())) {
                Text(tr(if (captured) R.string.terminal_keyboard_captured else R.string.terminal_keyboard_released),
                    Modifier.clipToBounds().padding(start = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    maxLines = 1, overflow = TextOverflow.Clip, style = MaterialTheme.typography.labelMedium)
            }
            Box(Modifier.width(if (toggle == null) 36.dp else 40.dp), contentAlignment = Alignment.Center) {
                AnimatedContent(notice || toggle == null, Modifier.size(22.dp), transitionSpec = {
                    fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                }, contentAlignment = Alignment.Center, label = "Terminal corner icon") { keyboard ->
                    if (keyboard) TerminalKeyboardGlyph(foreground, Modifier.size(18.dp))
                    else Icon(painterResource(R.drawable.ic_terminal_fullscreen), null, Modifier.size(22.dp))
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
internal fun TerminalKeyboardGlyph(ink: Color, modifier: Modifier) {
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
internal fun TerminalProgress(
    terminal: TerminalBuffer,
    indeterminateWhenIdle: Boolean = false,
    reserveSpace: Boolean = false,
    trackColor: Color = ProgressIndicatorDefaults.linearTrackColor,
) {
    val progress by terminal.progress.collectAsState()
    val status = progress shr 8
    val track = Modifier.fillMaxWidth().height(4.dp)
    if (status == 3 || (status == 0 && indeterminateWhenIdle)) LinearProgressIndicator(track, trackColor = trackColor)
    else if (status != 0) {
        val color = when (status) {
            2 -> MaterialTheme.colorScheme.error
            4 -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.primary
        }
        LinearProgressIndicator(progress = { (progress and 255) / 100f }, modifier = track, color = color,
            trackColor = trackColor)
    } else if (reserveSpace) Spacer(track)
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

private class TerminalViewport(context: Context, val input: TerminalView) : FrameLayout(context) {
    init {
        val surface = TerminalGpuSurface(context, input::postInvalidateOnAnimation)
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        input.surface = surface
        addView(input, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }
}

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
    private var fallbackCells = IntArray(0)
    lateinit var surface: TerminalGpuSurface
    private var observeOutput: Job? = null
    private val geometry = FloatArray(9)
    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    private var interactive = terminal.interactive
    private var capturing = false
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyph = StringBuilder(8)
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
    private val outline = Path()
    private var padding = terminalPaddingDp * resources.displayMetrics.density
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
            if (event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) openLink(event)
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
            this.fullscreen = fullscreen
            if (!fullscreen && hasFocus()) {
                isFocusable = false
                clearFocus()
            }
        }
        val paddingChanged = padding != contentPadding
        padding = contentPadding
        if (this.roundCorners != roundCorners || paddingChanged) {
            this.roundCorners = roundCorners
            updateOutline(width, height)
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

    private fun openLink(event: MotionEvent): Boolean {
        val x = event.x - textLeft
        val y = event.y - textTop
        if (x < 0 || y < 0) return false
        val value = terminal.linkAt(offset, (y / rowHeight()).toInt(), (x / cellWidth).toInt()) ?: return false
        val uri = Uri.parse(value)
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank()) return false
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
            ime.hideSoftInputFromWindow(windowToken, 0)
            clearFocus()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            pinching = false
            if (cells[2] > 0) parent.requestDisallowInterceptTouchEvent(true)
        }

        if (event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
            if (!pinching && action == MotionEvent.ACTION_POINTER_DOWN &&
                (0 until event.pointerCount).count { event.getToolType(it) == MotionEvent.TOOL_TYPE_FINGER } >= 2) {
                // The scale gesture owns all remaining events until the last finger lifts.
                pinching = true
                pinchInitialSize = sizeSp
                pinchSize = sizeSp.toFloat()
                scroller.forceFinished(true)
                parent.requestDisallowInterceptTouchEvent(true)
                val cancelled = MotionEvent.obtain(event)
                cancelled.action = MotionEvent.ACTION_CANCEL
                gestures.onTouchEvent(cancelled)
                cancelled.recycle()
            }
            scaling.onTouchEvent(event)
        }

        if (!pinching) gestures.onTouchEvent(event)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (pinching && pinchSize.roundToInt() != pinchInitialSize) {
                if (action == MotionEvent.ACTION_CANCEL) zoom(pinchInitialSize, false)
                else zoom(pinchSize.roundToInt(), true)
            }
            pinching = false
            parent.requestDisallowInterceptTouchEvent(false)
        }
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
        if (!gainFocus) {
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
                terminal.clipboard { text, query ->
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
        viewTreeObserver.removeOnPreDrawListener(observePosition)
        observeOutput?.cancel()
        observeOutput = null
        cursorUpdates = 0
        lastAnchor = null
        composingText = ""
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
        cellWidth = text.measureText("M").coerceAtLeast(1f)
        val measuredColumns = ((w - textLeft - textRight) / cellWidth).toInt().coerceIn(1, 512)
        val measuredRows = ((h - touchKeyInset - textTop - textBottom) / rowHeight()).toInt().coerceIn(1, 128)
        if (measuredColumns != columns || measuredRows != rows) {
            columns = measuredColumns
            rows = measuredRows
        }
        terminal.cellGeometry(cellWidth.roundToInt(), rowHeight().roundToInt())
        if (terminal.resize(rows, columns)) lineSerial = null
    }

    private fun color(value: Int) = when (value) {
        0 -> cells[8]
        1 -> cells[7]
        else -> value
    }

    private fun isWideContinuation(index: Int, column: Int): Boolean =
        column > 0 && cells[index] == -1 && cells[index - TerminalBuffer.fields + 9] > 1

    private fun drawGlyph(canvas: Canvas, x: Float, baseline: Float, span: Float, wide: Boolean) {
        if (!wide) {
            canvas.drawText(glyph, 0, glyph.length, x, baseline, text)
            return
        }
        val advance = text.measureText(glyph, 0, glyph.length)
        if (advance > span) text.textScaleX = span / advance
        canvas.drawText(glyph, 0, glyph.length, x + ((span - advance) / 2).coerceAtLeast(0f), baseline, text)
        text.textScaleX = 1f
    }

    private fun drawScreenBackground(canvas: Canvas, cellWidth: Float, rowHeight: Float) {
        for (row in 0 until rows) {
            val top = textTop + row * rowHeight
            val bottom = top + rowHeight
            fun bg(column: Int): Int {
                val index = TerminalBuffer.header + (row * columns + column) * TerminalBuffer.fields
                val owner = if (isWideContinuation(index, column)) index - TerminalBuffer.fields else index
                return color(cells[owner + 7])
            }
            fill.color = bg(0)
            canvas.drawRect(0f, top, textLeft, bottom, fill)
            val right = textLeft + columns * cellWidth
            fill.color = bg(columns - 1)
            canvas.drawRect(right, top, width.toFloat(), bottom, fill)
            if (row != 0 && row != rows - 1) continue
            for (column in 0 until columns) {
                val left = if (column == 0) 0f else textLeft + column * cellWidth
                val end = if (column == columns - 1) width.toFloat() else textLeft + (column + 1) * cellWidth
                fill.color = bg(column)
                if (row == 0) canvas.drawRect(left, 0f, end, top, fill)
                if (row == rows - 1) canvas.drawRect(left, bottom, end, height.toFloat(), fill)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Read only the header on the GPU path. Rows and image pixels remain in native snapshots.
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
        val ascent = text.ascent()
        val cellBaseline = (rowHeight - text.descent() - ascent) / 2
        val baseline = textTop + cellBaseline
        val radius = cornerRadius
        val stroke = 2 * resources.displayMetrics.density
        val cursorPhase = SystemClock.uptimeMillis() % 1000
        val blink = capturing && cells[0] >= 0 && cells[6] != 0
        if (blink) postInvalidateDelayed(500 - cursorPhase % 500)
        val cursorVisible = capturing && (!blink || cursorPhase < 500)
        val status = surface.drawStatus()
        if (status >= 0) {
            surface.setFont(text.typeface ?: Typeface.MONOSPACE, text.textSize, cellWidth, rowHeight, cellBaseline)
            geometry[0] = textLeft
            geometry[1] = textTop
            geometry[2] = width - textRight
            geometry[3] = height - touchKeyInset - textBottom
            geometry[4] = cellWidth
            geometry[5] = rowHeight
            geometry[6] = cellBaseline
            geometry[7] = radius
            geometry[8] = stroke
            terminal.publish(surface.renderer, offset, cells, geometry, focusColor, surface.generation, cursorVisible, capturing && !fullscreen)
            if (status > 0) return
            postInvalidateOnAnimation()
        }
        val arraySize = TerminalBuffer.header + rows * columns * TerminalBuffer.fields
        if (fallbackCells.size != arraySize) fallbackCells = IntArray(arraySize)
        terminal.snapshot(offset, fallbackCells)
        val header = cells
        cells = fallbackCells
        fill.style = Paint.Style.FILL
        fill.color = cells[8]
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, fill)
        val cursorRow = cells[0]
        val rawCursorColumn = cells[1]
        val cursorColumn = if (cursorRow in 0 until rows && rawCursorColumn in 1 until columns &&
            isWideContinuation(TerminalBuffer.header + (cursorRow * columns + rawCursorColumn) * TerminalBuffer.fields,
                rawCursorColumn)) rawCursorColumn - 1 else rawCursorColumn
        canvas.save()
        if (cells[10] != 0) {
            canvas.clipPath(outline)
            drawScreenBackground(canvas, cellWidth, rowHeight)
        }
        canvas.clipRect(textLeft, textTop, width - textRight, height - touchKeyInset - textBottom)
        for (row in 0 until rows) {
            val top = textTop + row * rowHeight
            for (column in 0 until columns) {
                val x = textLeft + column * cellWidth
                if (x + cellWidth * 2 < 0 || x > width) continue
                val i = TerminalBuffer.header + (row * columns + column) * TerminalBuffer.fields
                // The leading cell paints the full span. A continuation can still carry the old background.
                if (isWideContinuation(i, column)) continue
                val cursor = cursorVisible && row == cursorRow && column == cursorColumn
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
                    text.isUnderlineText = false
                    text.textSkewX = if (flags and 4 != 0) -.2f else 0f
                    text.isStrikeThruText = flags and 8 != 0
                    drawGlyph(canvas, x, baseline + row * rowHeight, span, cells[i + 9] > 1)
                }
                val underline = flags shr 5 and 7
                if ((underline != 0 || cells[i + 11] != 0) && flags and 16 == 0) {
                    fill.color = cells[i + 10].takeUnless { it == 0 || it == 1 } ?: color(cells[i + 6])
                    val line = top + rowHeight - stroke
                    if (underline <= 2) {
                        canvas.drawRect(x, line, x + span, line + 1, fill)
                        if (underline == 2) canvas.drawRect(x, line - 2, x + span, line - 1, fill)
                    } else {
                        val step = if (underline == 4) 3f else if (underline == 5) 6f else 1f
                        var i = 0f
                        while (i < span) {
                            val dy = if (underline == 3) kotlin.math.sin((x + i) * 1.6f) else 0f
                            canvas.drawRect(x + i, line + dy, x + minOf(span, i + if (underline == 5) 4 else 1), line + dy + 1, fill)
                            i += step
                        }
                    }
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
        cells = header
        if (capturing && !fullscreen) {
            fill.color = focusColor
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = 2 * resources.displayMetrics.density
            val inset = fill.strokeWidth / 2
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, fill)
        }
    }
}
