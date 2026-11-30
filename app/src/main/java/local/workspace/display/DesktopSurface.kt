package local.workspace.display

import android.view.MotionEvent
import android.view.InputDevice
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.Keep
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import local.workspace.model.TouchMode
import local.workspace.model.DisplayPath
import local.workspace.runtime.DesktopSession
import local.workspace.input.DesktopKeys
import local.workspace.input.LocalHardwareInputRouter
import local.workspace.input.PointerGestures
import kotlin.concurrent.thread

private class DesktopSurface(private val onReady: () -> Unit) {
    init { System.loadLibrary("workspace_wayland") }
    @Keep fun ready() = onReady()
    external fun run(surface: Surface?, socket: String, ahb: String, width: Int, height: Int, hz: Int,
        cap: Int, buffers: Int, acquire: Boolean, fullscreen: Boolean, keymap: String, statsSeconds: Int, guestUid: Int): String
    external fun event(type: Int, action: Int, code: Int, x: Double, y: Double)

    companion object {
        const val STOP = 0
        const val KEY = 1
        const val POINTER = 2
        const val BUTTON = 3
        const val TOUCH = 4
        const val AXIS = 5
        const val CANCEL = 6
        const val AXIS_STOP = 7
    }
}

internal class DesktopInputPort {
    var send: ((Int, Int) -> Unit)? = null

    fun tap(vararg codes: Int) {
        val output = send ?: return
        for (code in codes) output(0, code)
        for (index in codes.indices.reversed()) output(1, codes[index])
    }
}

@Composable
internal fun DesktopOutput(session: DesktopSession, input: DesktopInputPort, onToolbarToggle: () -> Unit,
    onReady: () -> Unit, onEnd: (String) -> Unit) {
    val settings = session.settings
    if (settings.display == DisplayPath.Headless) {
        val view = LocalView.current
        DisposableEffect(session) {
            val stopped = java.util.concurrent.atomic.AtomicBoolean()
            lateinit var host: DesktopSurface
            host = DesktopSurface {
                view.post {
                    if (stopped.get()) host.event(DesktopSurface.STOP, 0, 0, 0.0, 0.0)
                    else onReady()
                }
            }
            val (width, height) = settings.dimensions ?: (1920 to 1280)
            thread(name = "workspace-headless") {
                val result = host.run(null, session.socket.path, "", width, height, settings.refreshHz,
                    settings.frameCapHz, settings.buffers, false, true, session.keymap, settings.statisticsSeconds, session.guestUid)
                view.post { if (!stopped.get()) onEnd(result) }
            }
            onDispose {
                stopped.set(true)
                host.event(DesktopSurface.STOP, 0, 0, 0.0, 0.0)
            }
        }
        return
    }
    OutputWindow(settings)
    val keyboard = LocalHardwareInputRouter.current
    AndroidView(factory = { context ->
        object : SurfaceView(context) {
            @Volatile private var disposed = false
            private var running = false
            private var guestWidth = 0
            private var guestHeight = 0
            private val host: DesktopSurface = DesktopSurface {
                post {
                    if (!disposed) onReady()
                    else hostStop()
                }
            }
            private val keys = DesktopKeys(settings) { action, code ->
                host.event(DesktopSurface.KEY, action, code, 0.0, 0.0)
            }
            private var keyListener: AutoCloseable? = null
            private val gestures = PointerGestures(this, settings.touch == TouchMode.Trackpad,
                move = { x, y -> sendMotion(x, y, DesktopSurface.POINTER, 0, 0) },
                button = { code, down -> host.event(DesktopSurface.BUTTON, if (down) 0 else 1, code, 0.0, 0.0) },
                scroll = { x, y -> host.event(DesktopSurface.AXIS, 0, 1, x.toDouble(), y.toDouble()) },
                endScroll = { host.event(DesktopSurface.AXIS_STOP, 0, 0, 0.0, 0.0) },
                toggleToolbar = onToolbarToggle,
            )

            private fun hostStop() {
                host.event(DesktopSurface.STOP, 0, 0, 0.0, 0.0)
            }

            init {
                isFocusableInTouchMode = true
                requestFocus()
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        disposed = false
                    }
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        if (running || width < 1 || height < 1) return
                        val (renderWidth, renderHeight) = settings.dimensions ?: (width to height)
                        guestWidth = renderWidth
                        guestHeight = renderHeight
                        running = true
                        thread(name = "workspace-wayland") {
                            val result = try {
                                host.run(holder.surface, session.socket.path, session.ahbSocket?.path.orEmpty(),
                                    renderWidth, renderHeight, settings.refreshHz, settings.frameCapHz, settings.buffers,
                                    settings.acquireFence, true, session.keymap, settings.statisticsSeconds, session.guestUid)
                            } catch (error: Exception) {
                                error.localizedMessage ?: "Wayland 会话失败"
                            }
                            post { onEnd(result) }
                        }
                    }
                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        disposed = true
                        hostStop()
                    }
                })
            }

            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                keyListener = keyboard.listen(throughAccessibility = true, handler = keys::handle)
                input.send = { action, code -> host.event(DesktopSurface.KEY, action, code, 0.0, 0.0) }
            }

            override fun onDetachedFromWindow() {
                keyListener?.close()
                keyListener = null
                input.send = null
                keys.clear()
                gestures.cancel()
                super.onDetachedFromWindow()
            }

            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (!hasWindowFocus) {
                    keys.clear()
                    gestures.cancel()
                    host.event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
                }
            }

            private fun motion(event: MotionEvent, index: Int, type: Int, action: Int, code: Int = 0) {
                sendMotion(event.getX(index), event.getY(index), type, action, code)
            }

            private fun sendMotion(x: Float, y: Float, type: Int, action: Int, code: Int) {
                val w = guestWidth.coerceAtLeast(1)
                val h = guestHeight.coerceAtLeast(1)
                host.event(type, action, code,
                    x.toDouble() * w / width.coerceAtLeast(1),
                    y.toDouble() * h / height.coerceAtLeast(1))
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                val mouse = event.isFromSource(InputDevice.SOURCE_MOUSE)
                if (settings.touch == TouchMode.Disabled && !mouse)
                    return false
                if (!mouse && (settings.touch == TouchMode.Pointer || settings.touch == TouchMode.Trackpad))
                    return gestures.handle(event)
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    host.event(DesktopSurface.CANCEL, 0, 0, 0.0, 0.0)
                    return true
                }
                val idx = event.actionIndex
                if (!mouse) {
                    if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                        for (index in 0 until event.pointerCount)
                            motion(event, index, DesktopSurface.TOUCH, 2, event.getPointerId(index))
                    } else {
                        val up = event.actionMasked in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP)
                        motion(event, idx, DesktopSurface.TOUCH, if (up) 1 else 0, event.getPointerId(idx))
                    }
                } else if (event.pointerCount == 1) {
                    gestures.sync(event.x, event.y)
                    motion(event, idx, DesktopSurface.POINTER, 0)
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> motion(event, idx, DesktopSurface.BUTTON, 0, 272)
                        MotionEvent.ACTION_UP -> motion(event, idx, DesktopSurface.BUTTON, 1, 272)
                    }
                }
                return true
            }

            override fun onGenericMotionEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                        gestures.sync(event.x, event.y)
                        motion(event, 0, DesktopSurface.POINTER, 0)
                    }
                    MotionEvent.ACTION_SCROLL -> host.event(DesktopSurface.AXIS, 0, 0,
                        -10.0 * event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                        -10.0 * event.getAxisValue(MotionEvent.AXIS_VSCROLL))
                    MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                        val code = when (event.actionButton) {
                            MotionEvent.BUTTON_SECONDARY -> 273
                            MotionEvent.BUTTON_TERTIARY -> 274
                            MotionEvent.BUTTON_BACK -> 275
                            MotionEvent.BUTTON_FORWARD -> 276
                            else -> return super.onGenericMotionEvent(event)
                        }
                        motion(event, 0, DesktopSurface.BUTTON,
                            if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) 0 else 1, code)
                    }
                    else -> return super.onGenericMotionEvent(event)
                }
                return true
            }
        }
    }, modifier = Modifier.fillMaxSize())
}
