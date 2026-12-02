package local.workspace.ui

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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import local.workspace.model.StatisticsPosition
import kotlin.math.roundToInt

internal val StatisticsPosition.onLeft get() = this == StatisticsPosition.TopLeft || this == StatisticsPosition.BottomLeft
internal val StatisticsPosition.onTop get() = this == StatisticsPosition.TopLeft || this == StatisticsPosition.TopRight

@Composable
internal fun desktopOverlayInsets(avoidCutout: Boolean): WindowInsets {
    val bars = WindowInsets.systemBars.union(WindowInsets.ime)
    return if (avoidCutout) bars.union(WindowInsets.displayCutout) else bars
}

@Composable
internal fun BoxWithConstraintsScope.CornerDock(
    corner: StatisticsPosition,
    dock: (StatisticsPosition) -> Unit,
    onDragging: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    var measured by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val travel = with(density) {
        IntSize((maxWidth.roundToPx() - measured.width).coerceAtLeast(0),
            (maxHeight.roundToPx() - measured.height).coerceAtLeast(0))
    }
    val resting = IntOffset(if (corner.onLeft) 0 else travel.width, if (corner.onTop) 0 else travel.height)
    var dragging by remember { mutableStateOf<Offset?>(null) }
    val destination = dragging?.let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } ?: resting
    val position by animateIntOffsetAsState(destination, if (dragging != null) snap() else spring(),
        label = "Corner placement")
    val onDock by rememberUpdatedState(dock)
    val observeDrag by rememberUpdatedState(onDragging)
    val grip = Modifier.systemGestureExclusion().pointerInput(travel, corner) {
        detectDragGestures(onDragStart = {
            observeDrag(true)
            dragging = Offset(position.x.toFloat(), position.y.toFloat())
        }, onDragEnd = {
            val target = dragging ?: return@detectDragGestures
            val left = if (travel.width == 0) corner.onLeft else target.x < travel.width / 2f
            val top = if (travel.height == 0) corner.onTop else target.y < travel.height / 2f
            onDock(StatisticsPosition.entries.first { it.onLeft == left && it.onTop == top })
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
    Box(Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset { position }.then(modifier)
        .onSizeChanged { measured = it }) { content(grip) }
}

@Composable
internal fun CornerButtons(corner: StatisticsPosition, update: (StatisticsPosition) -> Unit) {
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
