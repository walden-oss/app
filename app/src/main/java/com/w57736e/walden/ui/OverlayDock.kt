package com.w57736e.walden.ui

import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.w57736e.walden.model.OverlayPlacement
import com.w57736e.walden.model.StatisticsPosition
import kotlin.math.roundToInt

internal val StatisticsPosition.onLeft get() = this == StatisticsPosition.TopLeft || this == StatisticsPosition.BottomLeft
internal val StatisticsPosition.onTop get() = this == StatisticsPosition.TopLeft || this == StatisticsPosition.TopRight
internal val desktopOverlayEdgeGap = 4.dp

@Composable
internal fun desktopOverlayInsets(avoidCutout: Boolean): WindowInsets =
    if (avoidCutout) WindowInsets.displayCutout else WindowInsets(0, 0, 0, 0)

@Composable
internal fun desktopOverlayStartInsets(limits: WindowInsets): WindowInsets =
    WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout).union(WindowInsets.ime).exclude(limits)

@Composable
internal fun BoxWithConstraintsScope.EdgeDock(
    placement: OverlayPlacement,
    dock: (OverlayPlacement) -> Unit,
    snapToEdge: Boolean = true,
    onDragging: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    initialInsets: WindowInsets? = null,
    content: @Composable (Modifier) -> Unit,
) {
    var measured by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val travel = with(density) {
        IntSize((maxWidth.roundToPx() - measured.width).coerceAtLeast(0),
            (maxHeight.roundToPx() - measured.height).coerceAtLeast(0))
    }
    val start = IntOffset(
        (initialInsets?.getLeft(density, direction) ?: 0).coerceAtMost(travel.width),
        (initialInsets?.getTop(density) ?: 0).coerceAtMost(travel.height),
    )
    val end = IntOffset(
        (travel.width - (initialInsets?.getRight(density, direction) ?: 0)).coerceAtLeast(start.x),
        (travel.height - (initialInsets?.getBottom(density) ?: 0)).coerceAtLeast(start.y),
    )
    val resting = IntOffset(start.x + (placement.x * (end.x - start.x)).roundToInt(),
        start.y + (placement.y * (end.y - start.y)).roundToInt())
    var dragging by remember { mutableStateOf<Offset?>(null) }
    var settling by remember { mutableStateOf(false) }
    val destination = dragging?.let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } ?: resting
    // Geometry changes such as rotation should clamp immediately. Drops animate only the last few pixels to an edge.
    val position by animateIntOffsetAsState(destination, if (settling) spring() else snap(),
        label = "Overlay placement", finishedListener = { settling = false })
    val onDock by rememberUpdatedState(dock)
    val observeDrag by rememberUpdatedState(onDragging)
    val currentPlacement by rememberUpdatedState(placement)
    val snapDistance = with(density) { 28.dp.toPx() }
    val grip = Modifier.systemGestureExclusion().pointerInput(travel, snapToEdge, snapDistance) {
        detectDragGestures(onDragStart = {
            settling = false
            observeDrag(true)
            dragging = Offset(position.x.toFloat(), position.y.toFloat())
        }, onDragEnd = {
            val target = dragging ?: return@detectDragGestures
            var x = if (travel.width > 0) target.x / travel.width else currentPlacement.x
            var y = if (travel.height > 0) target.y / travel.height else currentPlacement.y
            if (snapToEdge) {
                val toLeft = target.x
                val toTop = target.y
                val toRight = travel.width - target.x
                val toBottom = travel.height - target.y
                val horizontal = if (travel.width == 0) Float.MAX_VALUE else minOf(toLeft, toRight)
                val vertical = if (travel.height == 0) Float.MAX_VALUE else minOf(toTop, toBottom)
                if (minOf(horizontal, vertical) <= snapDistance) {
                    if (horizontal <= vertical) x = if (toLeft <= toRight) 0f else 1f
                    else y = if (toTop <= toBottom) 0f else 1f
                }
            }
            settling = snapToEdge
            onDock(OverlayPlacement(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f)))
            dragging = null
            observeDrag(false)
        }, onDragCancel = {
            dragging = null
            observeDrag(false)
        }) { change, delta ->
            change.consume()
            dragging = dragging?.let {
                Offset((it.x + delta.x).coerceIn(0f, travel.width.toFloat()),
                    (it.y + delta.y).coerceIn(0f, travel.height.toFloat()))
            }
        }
    }
    Box(Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset {
        IntOffset(position.x.coerceIn(0, travel.width), position.y.coerceIn(0, travel.height))
    }.then(modifier).onSizeChanged { measured = it }) { content(grip) }
}

@Composable
internal fun CornerButtons(corner: StatisticsPosition?, update: (StatisticsPosition) -> Unit) {
    ChoiceGroup(StatisticsPosition.entries, corner, update) { position ->
        val color = LocalContentColor.current
        val label = position.label
        Canvas(Modifier.size(19.dp).semantics { contentDescription = label }) {
            val stroke = 1.5.dp.toPx()
            drawRoundRect(color, Offset(stroke / 2, stroke / 2),
                Size(size.width - stroke, size.height - stroke), CornerRadius(3.dp.toPx()), style = Stroke(stroke))
            val dot = 2.3.dp.toPx()
            drawCircle(color, dot, Offset(size.width * if (position.onLeft) .30f else .70f,
                size.height * if (position.onTop) .30f else .70f))
        }
    }
}
