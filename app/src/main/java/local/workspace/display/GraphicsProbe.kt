package local.workspace.display

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.KeyEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import local.workspace.model.Settings
import local.workspace.model.TouchMode
import local.workspace.input.DesktopKeys
import local.workspace.input.KeyboardLayout
import local.workspace.input.LocalHardwareInputRouter
import kotlin.concurrent.thread

internal object NativeDisplay {
    init { System.loadLibrary("workspace_display") }
    external fun run(surface: Surface, path: Int, width: Int, height: Int, hz: Int,
        cap: Int, buffers: Int, acquire: Boolean, seconds: Int, token: Long): String
    external fun begin(): Long
    external fun stop(token: Long)
}

@Composable
internal fun OutputWindow(settings: Settings) {
    val window = (LocalContext.current as? Activity)?.window
    DisposableEffect(window, settings.fullscreen, settings.displayModeId, settings.hdr) {
        val oldMode = window?.attributes?.preferredDisplayModeId
        val oldColorMode = window?.colorMode
        val keepOn = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (window != null) window.attributes = window.attributes.apply {
            preferredDisplayModeId = settings.displayModeId
        }
        if (settings.hdr) window?.colorMode = ActivityInfo.COLOR_MODE_HDR
        if (settings.fullscreen) window?.insetsController?.hide(WindowInsets.Type.systemBars())
        onDispose {
            if (settings.fullscreen) window?.insetsController?.show(WindowInsets.Type.systemBars())
            if (window != null && oldMode != null) window.attributes = window.attributes.apply {
                preferredDisplayModeId = oldMode
            }
            if (window != null && oldColorMode != null) window.colorMode = oldColorMode
            if (!keepOn) window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}

@Composable
internal fun GraphicsProbe(settings: Settings, onEvent: (String) -> Unit, onComplete: (String) -> Unit) {
    OutputWindow(settings)
    val keyboard = LocalHardwareInputRouter.current
    AndroidView(factory = { context ->
        object : SurfaceView(context) {
            private val keys = DesktopKeys(settings) { action, code ->
                val label = if (action == KeyEvent.ACTION_DOWN) "按下" else "释放"
                onEvent("Linux ${KeyboardLayout.label(code)} ($code) $label")
            }
            private var listener: AutoCloseable? = null

            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                listener = keyboard.listen(handler = keys::handle)
            }

            override fun onDetachedFromWindow() {
                listener?.close()
                listener = null
                keys.clear()
                super.onDetachedFromWindow()
            }
        }.apply {
            isFocusableInTouchMode = true
            requestFocus()
            setOnTouchListener { _, event ->
                if (settings.touch == TouchMode.Disabled) false else {
                    if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN)
                        onEvent("${settings.touch.label} · ${event.x.toInt()}, ${event.y.toInt()}")
                    true
                }
            }
            holder.addCallback(object : SurfaceHolder.Callback {
                private var token: Long = 0
                override fun surfaceCreated(holder: SurfaceHolder) {
                    val (width, height) = settings.dimensions ?: (0 to 0)
                    token = NativeDisplay.begin()
                    val session = token
                    thread(name = "workspace-display") {
                        val result = runCatching {
                            NativeDisplay.run(holder.surface, settings.display.ordinal, width, height,
                                settings.refreshHz, settings.frameCapHz, settings.buffers, settings.acquireFence,
                                settings.benchmarkSeconds, session)
                        }.fold({ it }, { it.localizedMessage ?: "显示探针失败" })
                        post { if (token == session) onComplete(result) }
                    }
                }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    NativeDisplay.stop(token)
                    token = 0
                }
            })
        }
    }, modifier = Modifier.fillMaxSize())
}
