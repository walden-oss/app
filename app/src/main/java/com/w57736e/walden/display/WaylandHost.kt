package com.w57736e.walden.display

import android.view.Surface
import androidx.annotation.Keep

internal data class WaylandWindow(val id: Int, val parent: Int, val x: Int, val y: Int, val width: Int,
    val height: Int, val popup: Boolean, val title: String, val appId: String)

internal class DesktopSurface(private val onFirstFrame: () -> Unit,
    private val onStats: (FrameStatistics) -> Unit = {}, private val onWindow: (WaylandWindow) -> Unit = {},
    private val onEditor: (Int) -> Unit = {}, private val onPresented: (Int, Int) -> Unit = { _, _ -> }, private val onReady: () -> Unit) {
    init { System.loadLibrary("walden") }
    @Keep fun ready() = onReady()
    @Keep fun firstFrame() = onFirstFrame()
    @Keep fun windowPresented(window: Int, edgeColor: Int) = onPresented(window, edgeColor)
    @Keep fun focusedEditor(window: Int) = onEditor(window)
    @Keep fun frameStats(fps: Float, low: Float, shm: Int, ahb: Int, superseded: Int, cost: Float, width: Int, height: Int) =
        onStats(FrameStatistics(fps, low, shm, ahb, superseded, cost, width, height, null))
    @Keep fun windowChanged(id: Int, parent: Int, x: Int, y: Int, width: Int, height: Int, popup: Boolean,
                            title: ByteArray, appId: ByteArray) =
        onWindow(WaylandWindow(id, parent, x, y, width, height, popup, title.decodeToString(), appId.decodeToString()))

    private val frameHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    @Keep fun requestVsync(sequence: Long) {
        frameHandler.post {
            android.view.Choreographer.getInstance().postVsyncCallback { frame ->
                val timeline = frame.preferredFrameTimeline
                vsync(sequence, frame.frameTimeNanos, timeline.vsyncId, timeline.deadlineNanos)
            }
        }
    }

    private external fun vsync(sequence: Long, frameTime: Long, vsyncId: Long, deadline: Long)
    external fun run(surface: Surface?, socket: String, ahb: String, width: Int, height: Int, viewWidth: Int, viewHeight: Int, hz: Int,
        cap: Int, buffers: Int, acquire: Boolean, fullscreen: Boolean, keymap: String, statsSeconds: Int, guestUid: Int, graphicsOptions: Int, windowed: Boolean = false, outputScale: Int = 100): String
    external fun updateOutput(surface: Surface?, width: Int, height: Int, viewWidth: Int, viewHeight: Int, windowId: Int = 0)
    external fun event(type: Int, action: Int, code: Int, x: Double, y: Double, windowId: Int = 0)
    external fun editText(utf8: ByteArray, preedit: Boolean, windowId: Int = 0): Boolean
    external fun collectFrameStats(enabled: Boolean, trackLow: Boolean)

    companion object {
        const val STOP = 0
        const val KEY = 1
        const val POINTER = 2
        const val BUTTON = 3
        const val TOUCH = 4
        const val AXIS = 5
        const val CANCEL = 6
        const val AXIS_STOP = 7
        const val FOCUS = 12
        const val CLOSE = 13
        const val VISIBILITY = 14
    }
}
