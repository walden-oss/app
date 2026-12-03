package com.w57736e.walden.ui

import com.w57736e.walden.display.DesktopInputPort
import com.w57736e.walden.model.DesktopBackAction
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

@Composable
internal fun DesktopBackHandler(activity: ComponentActivity?, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    // The Wayland desktop handles Back even when Android is showing its keyboard.
    OverlayBackHandler(activity, onBack)
}

@Composable
private fun OverlayBackHandler(activity: ComponentActivity?, onBack: () -> Unit) {
    val currentBack by rememberUpdatedState(onBack)
    DisposableEffect(activity) {
        val dispatcher = activity?.onBackInvokedDispatcher
        val callback = OnBackInvokedCallback { currentBack() }
        dispatcher?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
        onDispose { dispatcher?.unregisterOnBackInvokedCallback(callback) }
    }
}

internal fun DesktopInputPort.handleBack(action: DesktopBackAction) {
    releaseCapture?.invoke()
    when (action) {
        DesktopBackAction.Backspace -> tap(14)
        DesktopBackAction.Escape -> tap(1)
        DesktopBackAction.Keyboard -> toggleIme?.invoke(false)
        DesktopBackAction.Ignore -> Unit
    }
}
