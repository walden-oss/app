package com.w57736e.walden.display

import android.os.SystemClock

internal data class FrameStatistics(
    val submittedFps: Float,
    val onePercentLow: Float,
    val shmFrames: Int,
    val ahbFrames: Int,
    val superseded: Int,
    val submitMillis: Float,
    val width: Int,
    val height: Int,
    val refreshHz: Float?,
    val sampledAt: Long = SystemClock.elapsedRealtimeNanos(),
)
