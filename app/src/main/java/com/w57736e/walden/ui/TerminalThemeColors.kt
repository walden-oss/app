package com.w57736e.walden.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.materialkolor.hct.Hct
import com.w57736e.walden.model.TerminalPalette
import kotlin.math.min

internal fun appTerminalPalette(scheme: ColorScheme, dark: Boolean): TerminalPalette {
    val primary = Hct.fromInt(scheme.primary.toArgb())
    val surface = Hct.fromInt(scheme.surface.toArgb())
    val tint = Hct.fromInt(scheme.surfaceTint.toArgb())
    val hueShift = (tint.hue - surface.hue + 540) % 360 - 180
    val neutral = Hct.from(
        (surface.hue + hueShift * .25 + 360) % 360,
        (surface.chroma * .75 + tint.chroma * .18).coerceAtMost(18.0),
        if (dark) (surface.tone + 10).coerceAtMost(24.0) else (surface.tone - 9).coerceAtLeast(82.0),
    )
    val background = neutral.toInt()
    val readableEnd = if (dark) 100 else 0
    val used = mutableSetOf<Int>()

    fun color(hue: Double, chroma: Double, tone: Int, contrast: Double, distinct: Boolean = false): Int {
        val range = if (dark) tone..readableEnd else tone downTo readableEnd
        for (candidate in range) {
            val argb = Hct.from(hue, chroma, candidate.toDouble()).toInt()
            if (ColorUtils.calculateContrast(argb, background) >= contrast && (!distinct || used.add(argb)))
                return argb
        }
        return Hct.from(hue, chroma, readableEnd.toDouble()).toInt()
    }

    val foreground = scheme.onSurface.toArgb().takeIf { ColorUtils.calculateContrast(it, background) >= 7 }
        ?: color(neutral.hue, neutral.chroma, if (dark) 91 else 13, 7.0)
    val cursor = color(primary.hue, primary.chroma, if (dark) 79 else 34, 4.5)
    val colors = listOf(0xffd44853, 0xff32a15b, 0xffb88416, 0xff427bd3, 0xffa955b0, 0xff189ba8)
    fun band(bright: Boolean): List<Int> {
        val shade = when {
            dark && bright -> 80
            dark -> 64
            bright -> 32
            else -> 43
        }
        val gray = shade + if (dark) -8 else 4
        val white = if (dark) (if (bright) 96 else 89) else (if (bright) 9 else 19)
        val muted = color(neutral.hue, min(neutral.chroma, 12.0), gray, 4.5, true)
        val chromatic = colors.map { base ->
            val semantic = Hct.fromInt(base.toInt())
            val rotation = ((primary.hue - semantic.hue + 540) % 360 - 180).coerceIn(-60.0, 60.0)
            val hue = (semantic.hue + rotation * .2 + 360) % 360
            val chroma = (semantic.chroma * .76 + primary.chroma * .16).coerceIn(32.0, 64.0)
            color(hue, chroma, shade, 4.5, true)
        }
        return listOf(muted) + chromatic + color(neutral.hue, min(neutral.chroma, 8.0), white, 4.5, true)
    }
    return TerminalPalette(foreground, background, cursor, band(false) + band(true))
}
