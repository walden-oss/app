package com.w57736e.walden.display

import com.w57736e.walden.R
import com.w57736e.walden.tr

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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import com.w57736e.walden.model.Settings
import com.w57736e.walden.model.DesktopOrientation
import com.w57736e.walden.model.TouchMode
import com.w57736e.walden.input.DesktopKeys
import com.w57736e.walden.input.KeyboardLayout
import com.w57736e.walden.input.LocalHardwareInputRouter
import kotlin.concurrent.thread

internal fun interface ProbeSample {
    fun onSample(line: String)
}

internal object NativeDisplay {
    init { System.loadLibrary("walden") }
    external fun run(surface: Surface, path: Int, width: Int, height: Int, hz: Int,
        cap: Int, buffers: Int, acquire: Boolean, seconds: Int, statistics: Int, sample: ProbeSample, token: Long): String
    external fun begin(): Long
    external fun stop(token: Long)
}

@Composable
internal fun OutputWindow(settings: Settings, orientation: DesktopOrientation = settings.desktop.orientation) {
    val activity = LocalContext.current as? Activity
    val window = activity?.window
    val previousOrientation = remember(activity) { activity?.requestedOrientation }
    DisposableEffect(activity) {
        onDispose {
            if (activity != null && previousOrientation != null && activity.requestedOrientation != previousOrientation)
                activity.requestedOrientation = previousOrientation
        }
    }
    LaunchedEffect(activity, orientation) {
        if (activity == null || previousOrientation == null) return@LaunchedEffect
        val requested = when (orientation) {
            DesktopOrientation.Auto -> previousOrientation
            DesktopOrientation.Landscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            DesktopOrientation.Portrait -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        if (activity.requestedOrientation != requested) activity.requestedOrientation = requested
    }
    DisposableEffect(window, settings.fullscreen, settings.displayModeId, settings.hdr, settings.desktop.keepAwake) {
        val oldMode = window?.attributes?.preferredDisplayModeId
        val oldColorMode = window?.colorMode
        val keepOn = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        if (settings.desktop.keepAwake) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
            if (!keepOn && settings.desktop.keepAwake) window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
                val label = if (action == KeyEvent.ACTION_DOWN) tr(R.string.text_pressed) else tr(R.string.text_released)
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
                        onEvent("${settings.touch.label} (${event.x.toInt()}, ${event.y.toInt()})")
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
                                settings.benchmarkSeconds, settings.statisticsSeconds,
                                ProbeSample { line -> post { if (token == session) onEvent(line) } }, session)
                        }.fold({ it }, { it.localizedMessage ?: tr(R.string.text_display_probe_failed) })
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
