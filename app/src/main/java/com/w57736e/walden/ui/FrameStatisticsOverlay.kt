package com.w57736e.walden.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.display.FrameStatistics
import com.w57736e.walden.model.StatisticsMetric
import com.w57736e.walden.model.StatisticsPreferences
import com.w57736e.walden.tr

@Composable
internal fun FrameStatisticsOverlay(options: StatisticsPreferences, readings: State<FrameSample?>,
    modifier: Modifier, allowBlur: Boolean) {
    val drawBlur = options.blurDp > 0 && options.opacity < 100 && allowBlur && rememberWindowBlurAvailable()
    val sample = readings.value
    if (drawBlur) {
        var position by remember { mutableStateOf<IntOffset?>(null) }
        // The non-touchable blur window follows the same draggable bounds as the regular card.
        FrameStatisticsCard(options, sample, modifier.alpha(0f).onGloballyPositioned {
            val point = it.positionInWindow()
            position = IntOffset(point.x.roundToInt(), point.y.roundToInt())
        }, background = false)
        position?.let { anchor ->
            StatisticsBlurWindow(options, anchor) {
                FrameStatisticsCard(options, sample, background = false)
            }
        }
    } else {
        FrameStatisticsCard(options, sample, modifier)
    }
}

@Composable
internal fun FrameStatisticsCard(options: StatisticsPreferences, sample: FrameSample?,
    modifier: Modifier = Modifier, background: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val reading = sample?.reading
    val panel = if (background) Modifier.background(colors.surfaceContainerHigh.copy(alpha = options.opacity / 100f),
        RoundedCornerShape(statisticsCorner)) else Modifier
    Column(modifier.widthIn(max = 208.dp).then(panel)
        .padding(horizontal = 8.dp, vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        when {
            options.metrics == setOf(StatisticsMetric.Fps) -> {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatisticsNumber(reading?.submittedFps)
                    StatisticsLabel(tr(R.string.stats_metric_fps))
                }
            }
            StatisticsMetric.Fps in options || StatisticsMetric.Low in options ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (StatisticsMetric.Fps in options)
                        StatisticsValue(reading?.submittedFps, tr(R.string.stats_submitted_fps))
                    if (StatisticsMetric.Low in options)
                        StatisticsValue(reading?.onePercentLow?.takeIf { it > 0 }, tr(R.string.stats_one_percent_low))
                }
        }
        if (StatisticsMetric.Graph in options) {
            val label = tr(R.string.stats_history)
            FrameHistory(sample?.history.orEmpty(), reading?.refreshHz, colors.primary,
                Modifier.fillMaxWidth().height(20.dp).semantics { contentDescription = label })
        }
        if (reading != null && options.metrics.any(StatisticsMetric::detail)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (StatisticsMetric.Resolution in options)
                    StatisticsLabel(tr(R.string.stats_dimensions, reading.width, reading.height))
                if (StatisticsMetric.Refresh in options)
                    reading.refreshHz?.let { StatisticsLabel(tr(R.string.stats_hz, it)) }
                if (StatisticsMetric.Submission in options)
                    StatisticsLabel(tr(R.string.stats_submit_only, reading.submitMillis))
                if (StatisticsMetric.Superseded in options)
                    StatisticsLabel(tr(R.string.stats_superseded_only, reading.superseded))
            }
            if (StatisticsMetric.Buffers in options)
                StatisticsLabel(tr(R.string.stats_transports, reading.shmFrames, reading.ahbFrames))
        }
    }
}

@Composable
private fun StatisticsLabel(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
}

internal data class FrameSample(val reading: FrameStatistics, val history: List<Float>) {
    companion object {
        fun append(previous: FrameSample?, reading: FrameStatistics, graph: Boolean): FrameSample = FrameSample(reading,
            if (graph) (previous?.history.orEmpty() + reading.submittedFps).takeLast(36) else emptyList())
    }
}

@Composable
private fun StatisticsValue(value: Float?, label: String) {
    Column {
        StatisticsNumber(value)
        StatisticsLabel(label)
    }
}

@Composable
private fun StatisticsNumber(value: Float?) {
    Text(value?.let { tr(R.string.stats_decimal, it) } ?: "–", style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace, maxLines = 1)
}

@Composable
private fun FrameHistory(samples: List<Float>, refresh: Float?, ink: Color, modifier: Modifier) {
    Canvas(modifier) {
        if (samples.isEmpty()) return@Canvas
        val max = maxOf(samples.max(), refresh ?: 60f, 1f)
        fun y(fps: Float) = size.height * (1 - fps / max) * .84f + size.height * .08f
        if (refresh != null) drawLine(ink.copy(alpha = .25f), Offset(0f, y(refresh)), Offset(size.width, y(refresh)))
        if (samples.size == 1) {
            drawCircle(ink, 2.dp.toPx(), Offset(size.width - 2.dp.toPx(), y(samples.first())))
            return@Canvas
        }
        val step = size.width / 35
        val line = Path()
        samples.forEachIndexed { index, fps ->
            val x = size.width - (samples.lastIndex - index) * step
            if (index == 0) line.moveTo(x, y(fps)) else line.lineTo(x, y(fps))
        }
        drawPath(line, ink, style = Stroke(width = 1.75.dp.toPx()))
    }
}
