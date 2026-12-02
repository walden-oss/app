package com.w57736e.walden.terminal

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import com.w57736e.walden.R
import com.w57736e.walden.model.TerminalRenderer
import com.w57736e.walden.model.TerminalShortcutPreferences
import com.w57736e.walden.tr
import com.w57736e.walden.ui.LocalTerminalFontSize
import com.w57736e.walden.ui.LocalTerminalPalette
import com.w57736e.walden.ui.LocalTerminalRenderer
import com.w57736e.walden.ui.LocalTerminalTypeface

internal const val terminalPaddingDp = 13
internal fun terminalLineHeight(paint: Paint) = ceil(paint.fontSpacing).coerceAtLeast(1f)

internal fun estimateTerminalRows(height: Dp, typeface: Typeface, fontSize: TextUnit, density: Density): Int =
    with(density) {
        val paint = Paint().apply {
            this.typeface = typeface
            this.textSize = fontSize.toPx()
        }
        ((height.toPx() - 2 * terminalPaddingDp.dp.toPx()) / terminalLineHeight(paint)).toInt().coerceIn(1, terminalMaxRows)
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
    val renderer = LocalTerminalRenderer.current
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
    val keyBottomGap = if (fullscreen) 0.dp else 6.dp
    var barHeightPx by remember(touchKeys?.density, density, keyBottomGap) {
        mutableStateOf(with(density) { touchKeys?.density?.barHeight?.plus(keyBottomGap)?.roundToPx() ?: 0 })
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
                    host.useRenderer(renderer)
                    host.input.update(focusColor, typeface, palette, textSize, sizeSp, fullscreen, roundCorners,
                        if (showTouchKeys) barHeightPx else 0, autoKeyboard, with(density) { contentPadding.toPx() }, fullscreen && avoidCutout)
                })
                if (showTouchKeys) TerminalTouchKeys(checkNotNull(touchKeys),
                    onKeyboard = { terminalView?.toggleKeyboard() },
                    onTap = { terminalView?.applyShortcut(it.tap) },
                    onHold = { it.hold?.let { chord -> terminalView?.applyShortcut(chord) } },
                    modifier = Modifier.align(Alignment.BottomCenter).zIndex(1f)
                        .onSizeChanged { barHeightPx = it.height }
                        .padding(start = if (fullscreen) 0.dp else 8.dp, end = if (fullscreen) 0.dp else 8.dp,
                            bottom = keyBottomGap)
                        .heightIn(max = maxOf(touchKeys.density.barHeight, maxHeight * .4f).coerceAtMost(maxHeight)),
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
    init { addView(input, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }

    fun useRenderer(renderer: TerminalRenderer) {
        val current = input.surface
        if (renderer == TerminalRenderer.Canvas) {
            if (current != null) {
                input.surface = null
                removeView(current)
                input.invalidate()
            }
        } else if (current == null) {
            val surface = TerminalGpuSurface(context, input::postInvalidateOnAnimation)
            input.surface = surface
            input.clearCanvasCache()
            addView(surface, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            input.invalidate()
        }
    }
}
