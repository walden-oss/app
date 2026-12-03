package com.w57736e.walden.display

import android.content.res.Configuration
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import com.w57736e.walden.model.DesktopOrientation
import com.w57736e.walden.model.DesktopPresentation
import com.w57736e.walden.model.DisplayPath
import com.w57736e.walden.model.Settings
import kotlin.math.roundToInt

internal data class DesktopGeometry(val nativeSize: Pair<Int, Int>, val portrait: Boolean,
    val refreshRates: List<Int>, val activeRefreshHz: Int?, val windowSize: IntSize) {
    fun resolve(settings: Settings, measured: IntSize = windowSize): Pair<Int, Int> {
        if (settings.followsWindow && measured.width > 0 && measured.height > 0) {
            val scale = minOf(settings.desktop.renderScale / 100.0, 8192.0 / maxOf(measured.width, measured.height))
            return (measured.width * scale).roundToInt().coerceAtLeast(64) to
                (measured.height * scale).roundToInt().coerceAtLeast(64)
        }
        return settings.dimensions?.let(::orient) ?: scaled(settings.desktop.renderScale)
    }

    fun scaled(percent: Int): Pair<Int, Int> {
        val (width, height) = nativeSize
        val scale = minOf(percent / 100.0, 8192.0 / maxOf(width, height))
        return orient((width * scale).roundToInt().coerceAtLeast(64) to
            (height * scale).roundToInt().coerceAtLeast(64))
    }

    fun orient(size: Pair<Int, Int>): Pair<Int, Int> =
        if ((size.first < size.second) == portrait) size else size.second to size.first
}

@Composable
internal fun desktopGeometry(settings: Settings, orientation: DesktopOrientation = settings.desktop.orientation): DesktopGeometry {
    val configuration = LocalConfiguration.current
    val view = LocalView.current
    val display = view.display
    val mode = display?.mode
    val native = mode?.let { it.physicalWidth to it.physicalHeight }
        ?: (configuration.screenWidthDp to configuration.screenHeightDp).let { (w, h) ->
            val density = configuration.densityDpi / 160f
            (w * density).roundToInt().coerceAtLeast(64) to (h * density).roundToInt().coerceAtLeast(64)
        }
    val activeRate = display?.refreshRate?.roundToInt()?.takeIf { it in 24..240 }
    val rates = display?.supportedModes.orEmpty().asSequence()
        .filter { (it.physicalWidth to it.physicalHeight) == native }
        .map { it.refreshRate.roundToInt() }.filter { it in 24..240 }.toList()
    val portrait = when (orientation) {
        DesktopOrientation.Auto -> configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        DesktopOrientation.Landscape -> false
        DesktopOrientation.Portrait -> true
    }
    val metrics = view.context.getSystemService(WindowManager::class.java)?.currentWindowMetrics
    val window = metrics?.let {
        val cutout = if (settings.desktop.avoidCutout)
            it.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout()) else android.graphics.Insets.NONE
        IntSize((it.bounds.width() - cutout.left - cutout.right).coerceAtLeast(0),
            (it.bounds.height() - cutout.top - cutout.bottom).coerceAtLeast(0))
    } ?: IntSize(view.width, view.height)
    return DesktopGeometry(native, portrait, (rates + listOfNotNull(activeRate)).distinct().sorted(), activeRate, window)
}

internal fun Pair<Int, Int>.dimensionLabel() = "$first × $second"

internal val Settings.followsWindow: Boolean
    get() = display != DisplayPath.Headless && (desktop.followWindow ?: (dimensions == null && desktop.renderScale == 100))

internal data class DesktopPlacement(val size: IntSize, val origin: IntOffset) {
    companion object {
        fun resolve(window: IntSize, guest: Pair<Int, Int>, mode: DesktopPresentation, pan: Offset): DesktopPlacement {
            val scaleX = window.width.toDouble() / guest.first
            val scaleY = window.height.toDouble() / guest.second
            val scale = when (mode) {
                DesktopPresentation.Fit -> minOf(scaleX, scaleY)
                DesktopPresentation.Fill -> maxOf(scaleX, scaleY)
                DesktopPresentation.Pixels -> 1.0
            }.coerceAtMost(32766.0 / maxOf(guest.first, guest.second))
            val width = (guest.first * scale).roundToInt().coerceAtLeast(1)
            val height = (guest.second * scale).roundToInt().coerceAtLeast(1)
            val x = window.width - width
            val y = window.height - height
            return DesktopPlacement(IntSize(width, height), IntOffset(
                (x * if (x < 0 && mode == DesktopPresentation.Pixels) pan.x else .5f).roundToInt(),
                (y * if (y < 0 && mode == DesktopPresentation.Pixels) pan.y else .5f).roundToInt()))
        }
    }
}
