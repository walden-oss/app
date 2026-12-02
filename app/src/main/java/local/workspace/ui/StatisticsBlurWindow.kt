package local.workspace.ui

import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import local.workspace.R
import local.workspace.model.StatisticsPosition
import local.workspace.model.StatisticsPreferences
import java.util.function.Consumer

internal val statisticsCorner = 11.dp
internal val desktopOverlayMargin = 6.dp

@Composable
internal fun rememberWindowBlurAvailable(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(WindowManager::class.java) }
    var available by remember(manager) { mutableStateOf(manager?.isCrossWindowBlurEnabled == true) }
    DisposableEffect(manager) {
        val listener = Consumer<Boolean> { available = it }
        manager?.addCrossWindowBlurEnabledListener(context.mainExecutor, listener)
        onDispose { manager?.removeCrossWindowBlurEnabledListener(listener) }
    }
    return available
}

@Composable
internal fun StatisticsBlurWindow(options: StatisticsPreferences, insets: WindowInsets, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val anchor = LocalView.current
    val parent = rememberCompositionContext()
    val render by rememberUpdatedState(content)
    val dialog = remember(context) { Dialog(context, R.style.Theme_Workspace_Statistics) }
    val window = requireNotNull(dialog.window)
    val background = remember(window) { GradientDrawable() }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val onLeft = options.position.onLeft
    val onTop = options.position.onTop
    val margin = with(density) { desktopOverlayMargin.roundToPx() }
    val x = margin + if (onLeft) insets.getLeft(density, direction) else insets.getRight(density, direction)
    val y = margin + if (onTop) insets.getTop(density) else insets.getBottom(density)
    val gravity = (if (onTop) Gravity.TOP else Gravity.BOTTOM) or (if (onLeft) Gravity.LEFT else Gravity.RIGHT)
    val blur = with(density) { options.blurDp.dp.roundToPx() }
    val cornerRadius = with(density) { statisticsCorner.toPx() }
    val tint = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = options.opacity / 100f).toArgb()
    DisposableEffect(dialog, anchor) {
        val view = ComposeView(context).apply {
            setParentCompositionContext(parent)
            setViewTreeLifecycleOwner(anchor.findViewTreeLifecycleOwner())
            setViewTreeSavedStateRegistryOwner(anchor.findViewTreeSavedStateRegistryOwner())
            setContent { render() }
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setBackgroundDrawable(background)
        dialog.setContentView(view)
        dialog.show()
        onDispose {
            dialog.dismiss()
            view.disposeComposition()
        }
    }
    SideEffect {
        background.cornerRadius = cornerRadius
        background.setColor(tint)
        window.setBackgroundBlurRadius(blur)
        val params = window.attributes
        params.gravity = gravity
        params.x = x
        params.y = y
        params.width = WindowManager.LayoutParams.WRAP_CONTENT
        params.height = WindowManager.LayoutParams.WRAP_CONTENT
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        params.fitInsetsTypes = 0
        window.attributes = params
    }
}
