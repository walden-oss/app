package com.w57736e.walden.ui

import com.w57736e.walden.R
import com.w57736e.walden.tr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import com.w57736e.walden.bridge.UsbAccess
import com.w57736e.walden.model.DevicePreferences

@Composable
internal fun UsbDeviceSettings(preferences: DevicePreferences, usb: UsbAccess, save: (DevicePreferences) -> Unit) {
    val devices by usb.devices.collectAsState()
    SettingsPanel(tr(R.string.text_usb_devices), action = {
        IconButton(onClick = usb::refresh) { Icon(Icons.Default.Refresh, tr(R.string.text_refresh_devices)) }
    }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!preferences.usbAuto && preferences.usbDevice.isEmpty(),
                { save(preferences.copy(usbAuto = false, usbDevice = "")) }, label = { Text(tr(R.string.text_off)) })
            FilterChip(preferences.usbAuto, { save(preferences.copy(usbAuto = true, usbDevice = "")) },
                label = { Text(tr(R.string.text_auto)) })
            for (device in devices.filterNot { it.input }) {
                FilterChip(!preferences.usbAuto && preferences.usbDevice == device.path,
                    { save(preferences.copy(usbAuto = false, usbDevice = device.path)) }, label = { Text(device.label) },
                    leadingIcon = if (device.allowed) { { Icon(Icons.Default.Check, tr(R.string.text_authorized)) } } else null)
            }
        }
        if (preferences.usbAuto) Text(tr(R.string.text_request_android_permission_when_a_usb_device_connects), style = MaterialTheme.typography.bodySmall)
        val selected = devices.firstOrNull { it.path == preferences.usbDevice }
        if (selected != null && !selected.allowed) {
            TextButton(onClick = { usb.request(selected.path) }) { Text(tr(R.string.text_authorize_this_device)) }
        }
        for (device in devices.filter { it.input }) {
            Text(tr(R.string.text_1_connected, device.label), style = MaterialTheme.typography.bodySmall)
        }
    }
}
