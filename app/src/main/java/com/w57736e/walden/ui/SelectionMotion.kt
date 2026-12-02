package com.w57736e.walden.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import kotlin.math.abs
import kotlin.math.floor

/** The anchors are measured in the scrolling group's coordinates, independent of its viewport. */
internal class SelectionAnchors {
    private var origin = Offset.Zero
    internal val items = mutableStateMapOf<Int, Rect>()

    fun group() = Modifier.onGloballyPositioned { origin = it.positionInRoot() }

    @Composable
    fun item(index: Int, indicatorWidth: Dp? = null, indicatorHeight: Dp? = null): Modifier {
        val density = LocalDensity.current
        val requestedWidth = with(density) { indicatorWidth?.toPx() }
        val requestedHeight = with(density) { indicatorHeight?.toPx() }
        return Modifier.onGloballyPositioned { coordinates ->
            val measured = coordinates.size
            val width = requestedWidth ?: measured.width.toFloat()
            val height = requestedHeight ?: measured.height.toFloat()
            items[index] = Rect(coordinates.positionInRoot() - origin +
                Offset((measured.width - width) / 2f, (measured.height - height) / 2f), Size(width, height))
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun BoxScope.SlidingSelection(
    anchors: SelectionAnchors,
    selected: Int,
    count: Int,
    color: Color,
    corner: Dp,
    itemColor: Color = Color.Transparent,
    itemCorner: Dp = corner,
    replaceItemBackground: Boolean = false,
) {
    val motion = MaterialTheme.motionScheme
    val position = animateFloatAsState(selected.coerceAtLeast(0).toFloat(), motion.fastSpatialSpec(), label = "Selection position")
    val opacity = animateFloatAsState(if (selected >= 0) 1f else 0f, motion.fastEffectsSpec(), label = "Selection visibility")
    Canvas(Modifier.matchParentSize()) {
        if (count == 0) return@Canvas
        val selectedPosition = position.value.coerceIn(0f, (count - 1).toFloat())
        val highlightAlpha = opacity.value.coerceIn(0f, 1f)
        for (index in 0 until count) {
            val item = anchors.items[index] ?: continue
            val coverage = if (replaceItemBackground) (1f - abs(index - selectedPosition)).coerceIn(0f, 1f) else 0f
            val alpha = 1f - highlightAlpha * coverage
            if (alpha > 0f) drawRoundRect(itemColor, item.topLeft, item.size, CornerRadius(itemCorner.toPx()), alpha = alpha)
        }
        if (highlightAlpha <= 0f) return@Canvas
        val index = selectedPosition
        val first = floor(index).toInt()
        val from = anchors.items[first] ?: anchors.items[selected] ?: return@Canvas
        val to = anchors.items[first + 1] ?: from
        val bounds = lerp(from, to, index - first)
        drawRoundRect(color, bounds.topLeft, bounds.size, CornerRadius(corner.toPx()), alpha = highlightAlpha)
    }
}
