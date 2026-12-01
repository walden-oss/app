package local.workspace.ui

import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun workspaceBackPreview(enabled: Boolean = true, onBack: () -> Unit): Modifier {
    val progress = remember { Animatable(0f) }
    var edge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    val scope = rememberCoroutineScope()
    PredictiveBackHandler(enabled) { events ->
        try {
            events.collect { event ->
                edge = event.swipeEdge
                progress.snapTo(event.progress)
            }
            progress.snapTo(0f)
            onBack()
        } catch (cancelled: CancellationException) {
            scope.launch { progress.animateTo(0f) }
            throw cancelled
        }
    }
    val amount = progress.value
    return Modifier.graphicsLayer {
        scaleX = 1f - amount * .08f
        scaleY = scaleX
        translationX = 28.dp.toPx() * amount * if (edge == BackEventCompat.EDGE_LEFT) 1 else -1
        shape = RoundedCornerShape((amount * 28).dp)
        clip = amount > 0f
    }
}

@Composable
internal fun DesktopBackHandler(activity: ComponentActivity?, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    // The Wayland desktop handles Back even when Android is showing its keyboard.
    OverlayBackHandler(activity, onBack)
}

@Composable
internal fun OverlayBackHandler(activity: ComponentActivity?, onBack: () -> Unit) {
    val currentBack by rememberUpdatedState(onBack)
    DisposableEffect(activity) {
        val dispatcher = activity?.onBackInvokedDispatcher
        val callback = OnBackInvokedCallback { currentBack() }
        dispatcher?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
        onDispose { dispatcher?.unregisterOnBackInvokedCallback(callback) }
    }
}
