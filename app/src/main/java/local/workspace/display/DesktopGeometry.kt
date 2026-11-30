package local.workspace.display

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import local.workspace.model.DesktopOrientation
import local.workspace.model.Settings
import kotlin.math.roundToInt

internal data class DesktopGeometry(val nativeSize: Pair<Int, Int>, val portrait: Boolean,
    val refreshRates: List<Int>, val activeRefreshHz: Int?) {
    fun resolve(settings: Settings): Pair<Int, Int> =
        settings.dimensions?.let(::orient) ?: scaled(settings.desktop.renderScale)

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
internal fun desktopGeometry(settings: Settings): DesktopGeometry {
    val configuration = LocalConfiguration.current
    val display = LocalView.current.display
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
    val portrait = when (settings.desktop.orientation) {
        DesktopOrientation.Auto -> configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        DesktopOrientation.Landscape -> false
        DesktopOrientation.Portrait -> true
    }
    return DesktopGeometry(native, portrait, (rates + listOfNotNull(activeRate)).distinct().sorted(), activeRate)
}

internal fun Pair<Int, Int>.dimensionLabel() = "$first × $second"
