package local.workspace.input

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

private fun InputManager.hasExternalTypingKeyboard(): Boolean = inputDeviceIds.any { id ->
    val device = getInputDevice(id)
    device != null && device.isEnabled && device.isExternal && !device.isVirtual &&
        device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
}

@Composable
internal fun rememberExternalTypingKeyboard(): Boolean {
    val manager = LocalContext.current.getSystemService(Context.INPUT_SERVICE) as InputManager
    var connected by remember(manager) { mutableStateOf(manager.hasExternalTypingKeyboard()) }
    DisposableEffect(manager) {
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { connected = manager.hasExternalTypingKeyboard() }
            override fun onInputDeviceChanged(deviceId: Int) { connected = manager.hasExternalTypingKeyboard() }
            override fun onInputDeviceRemoved(deviceId: Int) { connected = manager.hasExternalTypingKeyboard() }
        }
        manager.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        connected = manager.hasExternalTypingKeyboard()
        onDispose { manager.unregisterInputDeviceListener(listener) }
    }
    return connected
}
