package com.w57736e.walden.model

import org.json.JSONObject

/** Fractions of the space the overlay can travel after its own size is subtracted. */
internal data class OverlayPlacement(val x: Float, val y: Float) {
    val onLeft get() = x < .5f

    fun encode() = JSONObject().put("x", x.toDouble()).put("y", y.toDouble())

    companion object {
        fun decode(json: JSONObject?): OverlayPlacement? {
            val x = json?.optDouble("x")?.toFloat() ?: return null
            val y = json.optDouble("y").toFloat()
            return if (x in 0f..1f && y in 0f..1f) OverlayPlacement(x, y) else null
        }
    }
}

internal val StatisticsPosition.placement: OverlayPlacement
    get() = when (this) {
        StatisticsPosition.TopLeft -> OverlayPlacement(0f, 0f)
        StatisticsPosition.TopRight -> OverlayPlacement(1f, 0f)
        StatisticsPosition.BottomLeft -> OverlayPlacement(0f, 1f)
        StatisticsPosition.BottomRight -> OverlayPlacement(1f, 1f)
    }
