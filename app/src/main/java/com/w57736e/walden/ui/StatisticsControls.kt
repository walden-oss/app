package com.w57736e.walden.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.display.FrameStatistics
import com.w57736e.walden.model.StatisticsMetric
import com.w57736e.walden.model.OverlayPlacement
import com.w57736e.walden.model.StatisticsPreferences
import com.w57736e.walden.tr
import kotlin.math.roundToInt

@Composable
internal fun StatisticsControls(options: StatisticsPreferences, update: (StatisticsPreferences) -> Unit) {
    var opacity by remember(options.opacity) { mutableFloatStateOf(options.opacity.toFloat()) }
    var blur by remember(options.blurDp) { mutableFloatStateOf(options.blurDp.toFloat()) }
    val onlyFps = options.metrics == setOf(StatisticsMetric.Fps)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        StatisticsPreview(options.copy(opacity = opacity.roundToInt(), blurDp = blur.roundToInt())) {
            update(options.copy(placementOverride = it))
        }
        FilterChip(onlyFps, { update(options.copy(metrics = setOf(StatisticsMetric.Fps))) },
            label = { Text(tr(R.string.stats_fps_only)) },
            leadingIcon = if (onlyFps) { { Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) } } else null)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (metric in StatisticsMetric.entries) {
                val selected = metric in options
                FilterChip(selected, {
                    val metrics = if (selected) options.metrics - metric else options.metrics + metric
                    if (metrics.isNotEmpty()) update(options.copy(metrics = metrics))
                }, enabled = !selected || options.metrics.size > 1,
                    label = { Text(metric.label) },
                    leadingIcon = if (selected) { { Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) } } else null)
            }
        }
        CornerButtons(options.activePreset) {
            update(options.selectPreset(it))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatisticsSlider(Modifier.weight(1f), tr(R.string.text_opacity), tr(R.string.stats_opacity_value, opacity.roundToInt()),
                opacity, StatisticsPreferences.Opacity, 14, { opacity = it }) { update(options.copy(opacity = opacity.roundToInt())) }
            StatisticsSlider(Modifier.weight(1f), tr(R.string.stats_blur), tr(R.string.stats_blur_value, blur.roundToInt()),
                blur, StatisticsPreferences.Blur, 7, { blur = it }) { update(options.copy(blurDp = blur.roundToInt())) }
        }
        if (blur > 0f && !rememberWindowBlurAvailable()) Text(tr(R.string.stats_blur_unavailable),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun StatisticsSlider(modifier: Modifier, title: String, reading: String, value: Float, range: IntRange,
    steps: Int, change: (Float) -> Unit, save: () -> Unit) {
    val span = range.last - range.first
    val fraction = (value - range.first) / span
    val slider = remember(steps) { SliderState(value = fraction, steps = steps) }
    SideEffect { if (slider.value != fraction) slider.value = fraction }
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.labelMedium)
            Text(reading, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(state = slider, onValueChange = {
            slider.value = it
            change(range.first + it * span)
        }, modifier = Modifier.semantics {
            contentDescription = title
            stateDescription = reading
        }, onValueChangeFinished = save)
    }
}

@Composable
private fun StatisticsPreview(options: StatisticsPreferences, dock: (OverlayPlacement) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val sample = remember {
        FrameSample(FrameStatistics(119.8f, 97.4f, 0, 120, 1, 0.42f, 1920, 1080, 120f),
            listOf(92f, 109f, 105f, 117f, 118f, 105f, 119f, 120f, 92f, 118f, 120f, 118f, 120f, 119.8f))
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(132.dp).clip(MaterialTheme.shapes.large).padding(5.dp)) {
        Canvas(Modifier.matchParentSize().blur(options.blurDp.dp)) {
            drawRect(Brush.linearGradient(listOf(colors.primary, colors.tertiaryContainer, colors.secondary)))
            val width = size.width / 7
            val height = size.height / 3
            for (column in 0..6) for (row in 0..2) {
                if ((column + row) % 3 == 1) continue
                drawRoundRect(colors.surface.copy(alpha = .23f),
                    Offset(width * column + 6.dp.toPx(), height * row + 6.dp.toPx()),
                    Size((width - 12.dp.toPx()).coerceAtLeast(0f), (height - 12.dp.toPx()).coerceAtLeast(0f)),
                    CornerRadius(8.dp.toPx()))
            }
        }
        EdgeDock(options.placement, dock) { grip -> FrameStatisticsCard(options, sample, grip) }
    }
}
