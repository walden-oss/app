package com.w57736e.walden.launcher

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import com.w57736e.walden.R
import com.w57736e.walden.model.Settings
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

internal open class WindowInputFrame(context: Context) : FrameLayout(context) {
    val output get() = getChildAt(0) as WaylandInputView
    private var cursor: Drawable? = null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (output.emulatesPointer(event)) return output.dispatchTouchEvent(event)
        hideCursor()
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        hideCursor()
        return super.dispatchGenericMotionEvent(event)
    }

    fun pointAt(x: Float, y: Float): Int {
        for (i in childCount - 1 downTo 1) {
            val child = getChildAt(i) as? WindowInputFrame ?: continue
            if (x >= child.left && x < child.right && y >= child.top && y < child.bottom)
                return child.pointAt(x - child.left, y - child.top)
        }
        return output.pointAt(x, y)
    }

    fun showCursor(x: Float, y: Float) {
        val icon = cursor ?: context.getDrawable(R.drawable.ic_guest_pointer)!!.mutate().also {
            cursor = it
            overlay.add(it)
        }
        val left = x.toInt()
        val top = y.toInt()
        icon.setBounds(left, top, left + icon.intrinsicWidth, top + icon.intrinsicHeight)
        icon.invalidateSelf()
    }

    fun hideCursor() {
        cursor?.let { overlay.remove(it); cursor = null }
    }
}

internal class WindowLayers(context: Context, private val session: AppWindowSession, desktop: DesktopSession,
    keyboard: HardwareInputRouter, private val rootId: Int, private val rootInput: DesktopInputPort,
    initialSettings: Settings) : WindowInputFrame(context) {
    private var settings = initialSettings
    private val scale = desktop.windowScale
    private val root = surface(rootId, keyboard, this, rootInput)
    private var editing = false
    private class Layer(val content: WindowInputFrame, val popup: PopupWindow?)
    private val children = mutableMapOf<Int, Layer>()
    private var layers: List<WaylandWindow> = emptyList()

    init { addView(root); root.requestFocus() }

    private fun surface(id: Int, keyboard: HardwareInputRouter, frame: WindowInputFrame, input: DesktopInputPort,
                        embedded: Boolean = false): WaylandInputView {
        return object : WaylandInputView(context, settings, settings.touch, keyboard, input, id,
            toggleControls = { input.toggleIme?.invoke(true) }) {
            override fun moveGesture(x: Float, y: Float): Int {
                frame.showCursor(x, y)
                return frame.pointAt(x, y)
            }
            override fun hideGestureCursor() = frame.hideCursor()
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
                isFocusableInTouchMode = !embedded
                if (embedded) setZOrderMediaOverlay(true)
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

    fun show(children: List<WaylandWindow>, editor: Int, preferences: Settings) {
        if (settings !== preferences) {
            settings = preferences
            root.applyInput(settings)
            this.children.values.forEach { it.content.output.applyInput(settings) }
        }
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
        for (id in children.keys.toList().asReversed()) {
            if (layers.none { it.id == id }) removeLayer(id)
        }
        for (layer in layers) {
            val parent = if (layer.parent == rootId) this else children[layer.parent]?.content ?: continue
            if (!parent.isAttachedToWindow || layer.width <= 0 || layer.height <= 0) continue
            val x = scale.pixels(layer.x)
            val y = scale.pixels(layer.y)
            val w = scale.pixels(layer.width).coerceAtLeast(1)
            val h = scale.pixels(layer.height).coerceAtLeast(1)
            val node = children[layer.id] ?: run {
                val content = WindowInputFrame(context)
                content.addView(surface(layer.id, HardwareInputRouter(), content, DesktopInputPort(), embedded = !layer.popup))
                content.addOnLayoutChangeListener { _, _, _, _, _, l, t, r, b ->
                    if ((content.width != r - l || content.height != b - t) && layers.any { it.parent == layer.id })
                        post(::sync)
                }
                val popup = if (layer.popup) PopupWindow(content, w, h, false).apply {
                    setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                    isOutsideTouchable = true
                    setTouchModal(false)
                    inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
                    setTouchInterceptor { _, event ->
                        (event.actionMasked == MotionEvent.ACTION_OUTSIDE).also { if (it) session.closeWindow(layer.id) }
                    }
                } else null
                Layer(content, popup).also { children[layer.id] = it }
            }
            val popup = node.popup
            if (popup != null) {
                if (popup.isShowing) popup.update(parent, x, y - parent.height, w, h)
                else popup.showAsDropDown(parent, x, y - parent.height, Gravity.LEFT)
            } else {
                val previous = node.content.layoutParams as? LayoutParams
                if (previous?.width != w || previous.height != h || previous.leftMargin != x || previous.topMargin != y) {
                    val params = LayoutParams(w, h, Gravity.TOP or Gravity.LEFT).apply { leftMargin = x; topMargin = y }
                    if (node.content.parent == null) parent.addView(node.content, params) else node.content.layoutParams = params
                }
            }
        }
    }

    private fun removeLayer(id: Int) {
        val node = children.remove(id) ?: return
        if (node.popup != null) node.popup.dismiss() else (node.content.parent as? FrameLayout)?.removeView(node.content)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (changed && layers.isNotEmpty()) post(::sync)
    }

    override fun onDetachedFromWindow() {
        hideCursor()
        children.keys.toList().asReversed().forEach(::removeLayer)
        super.onDetachedFromWindow()
    }
}
