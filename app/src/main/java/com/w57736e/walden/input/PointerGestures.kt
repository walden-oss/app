package com.w57736e.walden.input

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot

/** Translates touch to pointer gestures before the viewport scales to the guest. */
internal class PointerGestures(
    private val view: View,
    private var relative: Boolean,
    var speed: Float,
    var tapToMove: Boolean,
    private val move: (Float, Float) -> Unit,
    private val button: (Int, Boolean) -> Unit,
    private val scroll: (Float, Float) -> Unit,
    private val endScroll: () -> Unit,
    private val toggleToolbar: (() -> Unit)?,
) {
    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
    private val density = view.resources.displayMetrics.density
    private var x = Float.NaN
    private var y = Float.NaN
    private var originX = 0f
    private var originY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastTap = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var fingers = 0
    private var moved = false
    private var scrolling = false
    private var holding = false
    private var toolbarChanged = false
    private val longPress = Runnable {
        if (fingers == 1 && !moved) hold()
    }

    fun sync(x: Float, y: Float) {
        this.x = x
        this.y = y
    }

    fun changeMode(trackpad: Boolean) {
        cancel()
        lastTap = 0
        relative = trackpad
    }

    fun handle(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancel()
                fingers = 1
                anchor(event.x, event.y)
                if (!relative && (tapToMove || x.isNaN())) place(event.x, event.y)
                else if (x.isNaN() || y.isNaN()) place(view.width / 2f, view.height / 2f)
                else place(x, y)
                val doubleTap = event.eventTime - lastTap in 1..ViewConfiguration.getDoubleTapTimeout().toLong() &&
                    hypot(event.x - lastTapX, event.y - lastTapY) <= slop * 3
                if (doubleTap) hold() else view.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                lastTap = 0
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                view.removeCallbacks(longPress)
                release()
                fingers = maxOf(fingers, event.pointerCount)
                val (cx, cy) = centroid(event)
                anchor(cx, cy)
            }
            MotionEvent.ACTION_MOVE -> {
                val (cx, cy) = centroid(event)
                val dx = cx - lastX
                val dy = cy - lastY
                val distance = hypot(cx - originX, cy - originY)
                if (distance > slop && !moved) {
                    moved = true
                    view.removeCallbacks(longPress)
                }
                if (fingers == 1) {
                    if (relative) place(x + dx * speed, y + dy * speed)
                    else if (moved || tapToMove) place(cx, cy)
                } else if (event.pointerCount == 2 && fingers == 2 && moved) {
                    scrolling = true
                    scroll(-dx / density, -dy / density)
                } else if (toggleToolbar != null && event.pointerCount == 3 && fingers == 3 &&
                    !toolbarChanged && cy - originY > slop * 5 && abs(cx - originX) < cy - originY) {
                    toolbarChanged = true
                    toggleToolbar.invoke()
                }
                lastX = cx
                lastY = cy
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val (cx, cy) = centroid(event, event.actionIndex)
                lastX = cx
                lastY = cy
            }
            MotionEvent.ACTION_UP -> {
                view.removeCallbacks(longPress)
                if (holding) release()
                else if (!moved) {
                    val code = when (fingers) { 1 -> 272; 2 -> 273; 3 -> 274; else -> 0 }
                    if (code != 0) {
                        button(code, true)
                        button(code, false)
                    }
                    if (fingers == 1) {
                        lastTap = event.eventTime
                        lastTapX = event.x
                        lastTapY = event.y
                    }
                }
                cancel()
            }
            MotionEvent.ACTION_CANCEL -> cancel()
        }
        return true
    }

    fun cancel() {
        view.removeCallbacks(longPress)
        release()
        if (scrolling) endScroll()
        scrolling = false
        fingers = 0
        moved = false
        toolbarChanged = false
    }

    private fun anchor(x: Float, y: Float) {
        originX = x
        originY = y
        lastX = x
        lastY = y
    }

    private fun centroid(event: MotionEvent, omit: Int = -1): Pair<Float, Float> {
        var row = 0f
        var column = 0f
        for (index in 0 until event.pointerCount) {
            if (index == omit) continue
            row += event.getX(index)
            column += event.getY(index)
        }
        val count = event.pointerCount - if (omit >= 0) 1 else 0
        return row / count to column / count
    }

    private fun place(x: Float, y: Float) {
        sync(x.coerceIn(0f, (view.width - 1f).coerceAtLeast(0f)),
            y.coerceIn(0f, (view.height - 1f).coerceAtLeast(0f)))
        move(this.x, this.y)
    }

    private fun hold() {
        if (!holding) {
            button(272, true)
            holding = true
        }
    }

    private fun release() {
        if (holding) {
            button(272, false)
            holding = false
        }
    }
}
