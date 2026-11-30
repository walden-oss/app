package local.workspace.display

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import local.workspace.model.DesktopOrientation
import local.workspace.model.Settings

internal data class DesktopGeometry(val nativeSize: Pair<Int, Int>, val portrait: Boolean) {
    fun resolve(settings: Settings): Pair<Int, Int> = settings.dimensions?.let(::orient) ?: orient(
        scale(nativeSize.first, settings.desktop.renderScale) to scale(nativeSize.second, settings.desktop.renderScale))

    fun orient(size: Pair<Int, Int>): Pair<Int, Int> =
        if ((size.first < size.second) == portrait) size else size.second to size.first

    private fun scale(pixels: Int, percent: Int) = (pixels.toLong() * percent / 100).coerceIn(64, 8192).toInt()
}

@Composable
internal fun desktopGeometry(settings: Settings): DesktopGeometry {
    val configuration = LocalConfiguration.current
    val mode = LocalView.current.display?.mode
    val native = mode?.let { it.physicalWidth to it.physicalHeight } ?: (1920 to 1280)
    val portrait = when (settings.desktop.orientation) {
        DesktopOrientation.Auto -> configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        DesktopOrientation.Landscape -> false
        DesktopOrientation.Portrait -> true
    }
    return DesktopGeometry(native, portrait)
}

internal fun Pair<Int, Int>.dimensionLabel() = "$first × $second"
