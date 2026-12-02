package com.w57736e.walden.input

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

private fun InputManager.hasPhysicalTypingKeyboard(): Boolean = inputDeviceIds.any { id ->
    val device = getInputDevice(id)
    id >= 0 && device != null && device.isEnabled && !device.isVirtual &&
        device.supportsSource(InputDevice.SOURCE_KEYBOARD) &&
        (device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC ||
            device.hasKeys(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_Z, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE).all { it })
}

@Composable
internal fun rememberPhysicalTypingKeyboard(): Boolean {
    val manager = LocalContext.current.getSystemService(Context.INPUT_SERVICE) as InputManager
    var connected by remember(manager) { mutableStateOf(manager.hasPhysicalTypingKeyboard()) }
    DisposableEffect(manager) {
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { connected = manager.hasPhysicalTypingKeyboard() }
            override fun onInputDeviceChanged(deviceId: Int) { connected = manager.hasPhysicalTypingKeyboard() }
            override fun onInputDeviceRemoved(deviceId: Int) { connected = manager.hasPhysicalTypingKeyboard() }
        }
        manager.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        connected = manager.hasPhysicalTypingKeyboard()
        onDispose { manager.unregisterInputDeviceListener(listener) }
    }
    return connected
}
