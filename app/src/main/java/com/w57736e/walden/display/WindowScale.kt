package com.w57736e.walden.display

import kotlin.math.roundToInt

internal class WindowScale(private val renderPercent: Int, val interfacePercent: Int) {
    fun raster(pixels: Int) = (pixels * (renderPercent / 100.0)).roundToInt().coerceAtLeast(1)
    fun logical(pixels: Int) = (pixels * (renderPercent.toDouble() / interfacePercent)).roundToInt()
    fun pixels(logical: Int) = (logical * (interfacePercent.toDouble() / renderPercent)).roundToInt()
}
