package com.w57736e.walden.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.model.DesktopOrientation
import com.w57736e.walden.model.SpeakerMode
import com.w57736e.walden.model.TouchMode
import com.w57736e.walden.tr

@Composable
internal fun OrientationChoices(value: DesktopOrientation, select: (DesktopOrientation) -> Unit) {
    ChoiceGroup(DesktopOrientation.entries, value, select, accessibleLabel = { it.label },
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp)) {
        val icon = when (it) {
            DesktopOrientation.Auto -> R.drawable.ic_orientation_auto
            DesktopOrientation.Landscape -> R.drawable.ic_orientation_landscape
            DesktopOrientation.Portrait -> R.drawable.ic_orientation_portrait
        }
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun TouchChoices(value: TouchMode, select: (TouchMode) -> Unit, compact: Boolean = false) {
    DesktopModeChoices(TouchMode.entries, value, select, { it.label },
        labelWidth = if (compact) Dp.Infinity else 560.dp, title = if (compact) tr(R.string.text_touch_mode) else null) {
        DesktopIcon(when (it) {
            TouchMode.Direct -> DesktopGlyph.DirectTouch
            TouchMode.Pointer -> DesktopGlyph.Pointer
            TouchMode.Disabled -> DesktopGlyph.Disabled
            TouchMode.Trackpad -> DesktopGlyph.Trackpad
        }, Modifier.size(18.dp))
    }
}

@Composable
internal fun SpeakerChoices(value: SpeakerMode, select: (SpeakerMode) -> Unit) {
    DesktopModeChoices(SpeakerMode.entries, value, select, { it.label },
        labelWidth = 290.dp, title = tr(R.string.text_speakers)) {
        DesktopIcon(when (it) {
            SpeakerMode.Auto -> DesktopGlyph.SpeakerAuto
            SpeakerMode.Enabled -> DesktopGlyph.Speaker
            SpeakerMode.Disabled -> DesktopGlyph.SpeakerOff
        }, Modifier.size(18.dp))
    }
}

@Composable
private fun <T> DesktopModeChoices(options: List<T>, value: T, select: (T) -> Unit, label: (T) -> String,
    labelWidth: Dp, title: String?, glyph: @Composable (T) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val showLabels = maxWidth >= labelWidth
        Column {
            if (title != null || !showLabels) {
                ControlGroupLabel(title, if (showLabels) null else label(value))
            }
            ChoiceGroup(options, value, select, accessibleLabel = if (showLabels) null else label,
                contentPadding = PaddingValues(horizontal = if (showLabels) 6.dp else 2.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    glyph(it)
                    if (showLabels) Text(label(it), Modifier.padding(start = 5.dp),
                        style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun ControlGroupLabel(title: String?, value: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (title != null) Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (value != null) Text(value, Modifier.padding(start = if (title == null) 0.dp else 6.dp),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal enum class DesktopGlyph {
    Keyboard, Shortcuts, DirectTouch, Pointer, Trackpad, Disabled, Speaker, SpeakerOff, SpeakerAuto, Microphone, Camera,
}

@Composable
internal fun DesktopIcon(glyph: DesktopGlyph, modifier: Modifier = Modifier) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        withTransform({ scale(size.width / 24f, size.height / 24f, Offset.Zero) }) {
            val stroke = Stroke(1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun line(x: Float, y: Float, endX: Float, endY: Float) =
                drawLine(color, Offset(x, y), Offset(endX, endY), stroke.width, StrokeCap.Round)
            fun box(x: Float, y: Float, w: Float, h: Float) =
                drawRoundRect(color, Offset(x, y), Size(w, h), CornerRadius(2f), style = stroke)
            fun path(vararg points: Float) {
                drawPath(Path().apply {
                    moveTo(points[0], points[1])
                    for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
                    close()
                }, color, style = stroke)
            }
            when (glyph) {
                DesktopGlyph.Keyboard -> {
                    box(2f, 5f, 20f, 14f)
                    for (y in listOf(9f, 12f)) for (x in listOf(6f, 9f, 12f, 15f, 18f))
                        drawCircle(color, .65f, Offset(x, y))
                    line(8f, 15.5f, 16f, 15.5f)
                }
                DesktopGlyph.Shortcuts -> {
                    box(2f, 5f, 9f, 14f)
                    box(14f, 5f, 8f, 6f)
                    box(14f, 13f, 8f, 6f)
                    line(5f, 12f, 8f, 12f)
                }
                DesktopGlyph.DirectTouch -> {
                    drawArc(color, 138f, 264f, false, Offset(3f, 1.5f), Size(11f, 11f), style = stroke)
                    path(7f, 14f, 7f, 7f, 10f, 7f, 10f, 12f, 17f, 13f, 20f, 16f, 18f, 22f, 11f, 22f, 5f, 17f)
                }
                DesktopGlyph.Pointer -> path(5f, 3f, 20f, 13f, 13f, 14f, 10f, 21f)
                DesktopGlyph.Trackpad -> {
                    box(3f, 4f, 18f, 16f)
                    line(4f, 15f, 20f, 15f)
                    line(12f, 15f, 12f, 19f)
                }
                DesktopGlyph.Disabled -> {
                    drawCircle(color, 8.5f, Offset(12f, 12f), style = stroke)
                    line(6f, 6f, 18f, 18f)
                }
                DesktopGlyph.Speaker, DesktopGlyph.SpeakerOff, DesktopGlyph.SpeakerAuto -> {
                    path(3f, 9f, 6.5f, 9f, 12f, 5f, 12f, 19f, 6.5f, 15f, 3f, 15f)
                    when (glyph) {
                        DesktopGlyph.Speaker -> {
                            drawArc(color, -54f, 108f, false, Offset(9f, 6.5f), Size(11f, 11f), style = stroke)
                            drawArc(color, -53f, 106f, false, Offset(7f, 3f), Size(16f, 18f), style = stroke)
                        }
                        DesktopGlyph.SpeakerAuto -> {
                            line(15.5f, 15f, 18.2f, 9f)
                            line(18.2f, 9f, 21f, 15f)
                            line(16.5f, 13.2f, 20f, 13.2f)
                        }
                        else -> {
                            line(16f, 10f, 21f, 15f)
                            line(21f, 10f, 16f, 15f)
                        }
                    }
                }
                DesktopGlyph.Microphone -> {
                    box(9f, 3f, 6f, 11f)
                    drawArc(color, 0f, 180f, false, Offset(6f, 6f), Size(12f, 12f), style = stroke)
                    line(12f, 18f, 12f, 21f)
                    line(9f, 21f, 15f, 21f)
                }
                DesktopGlyph.Camera -> {
                    box(3f, 7f, 18f, 13f)
                    line(9f, 4f, 15f, 4f)
                    drawCircle(color, 3.2f, Offset(12f, 13.5f), style = stroke)
                }
            }
        }
    }
}
