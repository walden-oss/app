package com.w57736e.walden.launcher

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.widget.FrameLayout
import android.widget.PopupWindow
import com.w57736e.walden.display.DesktopSurface
import com.w57736e.walden.display.DesktopInputPort
import com.w57736e.walden.display.WaylandInputView
import com.w57736e.walden.display.WaylandWindow
import com.w57736e.walden.input.HardwareInputRouter
import com.w57736e.walden.runtime.DesktopSession

internal class WindowLayers(context: Context, private val session: AppWindowSession, desktop: DesktopSession,
    keyboard: HardwareInputRouter, private val rootId: Int) : FrameLayout(context) {
    private val settings = desktop.settings
    private val scale = desktop.windowScale
    private val root = output(rootId, keyboard)
    private var editing = false
    private val popups = mutableMapOf<Int, PopupWindow>()
    private var layers: List<WaylandWindow> = emptyList()

    init { addView(root); root.requestFocus() }

    private fun output(id: Int, keyboard: HardwareInputRouter): WaylandInputView {
        val input = DesktopInputPort()
        return object : WaylandInputView(context, settings, settings.touch, keyboard, input, id,
            toggleControls = { input.toggleIme?.invoke(true) }) {
            override val host = session.host
            override val inputSize get() = scale.logical(width) to scale.logical(height)
            override val keyboardWindowId get() = layers.lastOrNull { it.popup }?.id ?: rootId
            override fun onWindowVisibilityChanged(visibility: Int) {
                super.onWindowVisibilityChanged(visibility)
                if (isAttachedToWindow) host.event(DesktopSurface.VISIBILITY, if (visibility == VISIBLE) 1 else 0,
                    0, 0.0, 0.0, windowId)
            }
            init {
                setSurfaceLifecycle(SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT)
                isFocusableInTouchMode = true
                if (id != rootId) holder.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {}
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                        if (w > 0 && h > 0) host.updateOutput(holder.surface, scale.raster(width), scale.raster(height), width, height, id)
                    }
                    override fun surfaceDestroyed(holder: SurfaceHolder) = host.updateOutput(null, 0, 0, 0, 0, id)
                })
            }
        }
    }

    fun show(children: List<WaylandWindow>, editor: Int) {
        val acceptsText = editor == rootId || children.any { it.id == editor }
        if (editing != acceptsText) {
            editing = acceptsText
            if (hasWindowFocus()) root.setImeVisible(editing)
        }
        if (layers == children) return
        layers = children
        if (isAttachedToWindow && isLaidOut) sync()
    }

    private fun sync() {
        for (id in popups.keys.toList().asReversed()) {
            if (layers.none { it.id == id }) popups.remove(id)?.dismiss()
        }
        for (layer in layers) {
            val anchor = if (layer.parent == rootId) root else popups[layer.parent]?.contentView ?: continue
            if (!anchor.isAttachedToWindow || layer.width <= 0 || layer.height <= 0) continue
            val x = scale.pixels(layer.x)
            val y = scale.pixels(layer.y) - anchor.height
            val width = scale.pixels(layer.width).coerceAtLeast(1)
            val height = scale.pixels(layer.height).coerceAtLeast(1)
            val popup = popups[layer.id]
            if (popup != null) popup.update(anchor, x, y, width, height)
            else {
                val view = output(layer.id, HardwareInputRouter())
                popups[layer.id] = PopupWindow(view, width, height, false).apply {
                    setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                    isOutsideTouchable = layer.popup
                    setTouchModal(false)
                    inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
                    setTouchInterceptor { _, event ->
                        (event.actionMasked == MotionEvent.ACTION_OUTSIDE && layer.popup).also {
                            if (it) session.closeWindow(layer.id)
                        }
                    }
                    showAsDropDown(anchor, x, y, Gravity.LEFT)
                }
                view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    if (layers.any { it.parent == layer.id }) post(::sync)
                }
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (changed && layers.isNotEmpty()) post(::sync)
    }

    override fun onDetachedFromWindow() {
        popups.values.toList().asReversed().forEach(PopupWindow::dismiss)
        popups.clear()
        super.onDetachedFromWindow()
    }
}
