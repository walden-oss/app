package local.workspace.ui

import local.workspace.R
import local.workspace.tr

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import local.workspace.bridge.AudioRoutes
import local.workspace.bridge.UsbAccess
import local.workspace.model.DevicePreferences
import local.workspace.model.SpeakerMode
import local.workspace.model.RuntimeMode

@Composable
internal fun ShizukuBanner(status: String, authorized: Boolean, connect: () -> Unit) {
    WorkspaceHero("Shizuku", graphic = {
        Image(painterResource(R.drawable.shizuku_launcher), contentDescription = null, Modifier.size(58.dp))
    }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (authorized) Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(status, style = MaterialTheme.typography.labelLarge)
        }
        if (!authorized) Button(onClick = connect) { Text(tr(R.string.text_connect)) }
    }
}

@Composable
internal fun DeviceSettings(preferences: DevicePreferences, shizuku: String, authorized: Boolean,
    usb: UsbAccess, connectShizuku: () -> Unit, runtime: RuntimeMode, global: Boolean,
    save: (DevicePreferences) -> Unit) {
    val context = LocalContext.current
    val current by rememberUpdatedState(preferences)
    val update by rememberUpdatedState(save)
    var denied by remember { mutableStateOf("") }
    var bluetoothAllowed by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
    }
    var wifiAllowed by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
    }
    val wifi = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        wifiAllowed = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        denied = if (wifiAllowed) "" else tr(R.string.system_wifi_permission_missing)
    }
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        bluetoothAllowed = granted
        denied = if (granted) "" else tr(R.string.text_bluetooth_permission_denied)
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) update(current.copy(microphone = true))
        denied = if (granted) "" else tr(R.string.text_microphone_permission_denied)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) update(current.copy(camera = true))
        denied = if (granted) "" else tr(R.string.text_camera_permission_denied)
    }

    if (global) ShizukuBanner(shizuku, authorized, connectShizuku)
    SettingsPanel(tr(R.string.text_status_sync)) {
        ToggleRow(tr(R.string.system_device_status), tr(R.string.text_read_only_status), preferences.status) {
            save(preferences.copy(status = it))
        }
        if (runtime != RuntimeMode.Chroot) ToggleRow(tr(R.string.text_proot_system_statistics), tr(R.string.text_cpu_memory_and_load), preferences.syncStats) {
            save(preferences.copy(syncStats = it))
        }
        if (preferences.status && !wifiAllowed) TextButton(onClick = {
            wifi.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        }) { Text(tr(R.string.system_wifi_authorize)) }
        if (preferences.status && !bluetoothAllowed) TextButton(onClick = { bluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT) }) {
            Text(tr(R.string.text_authorize_bluetooth_status))
        }
    }
    SettingsPanel(tr(R.string.text_audio_and_camera)) {
        Text(tr(R.string.text_speakers), style = MaterialTheme.typography.titleSmall)
        Text(tr(R.string.text_auto_enables_playback_in_chroot_proot_can_be_enabled_manually), style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (mode in SpeakerMode.entries) {
                FilterChip(preferences.speaker == mode, { save(preferences.copy(speaker = mode)) },
                    label = { Text(mode.label) })
            }
        }
        if (preferences.speaker != SpeakerMode.Disabled)
            AudioRouteChoices(true, preferences.audioOutput) { save(preferences.copy(audioOutput = it)) }
        ToggleRow(tr(R.string.text_microphone), tr(R.string.text_capture_while_the_desktop_is_in_the_foreground), preferences.microphone) {
            if (!it) save(preferences.copy(microphone = false))
            else microphone.launch(Manifest.permission.RECORD_AUDIO)
        }
        if (preferences.microphone) AudioRouteChoices(false, preferences.audioInput) { save(preferences.copy(audioInput = it)) }
        ToggleRow(tr(R.string.text_camera), "JPEG / MJPEG", preferences.camera) {
            if (!it) save(preferences.copy(camera = false))
            else camera.launch(Manifest.permission.CAMERA)
        }
        Text(tr(R.string.text_applies_the_next_time_the_desktop_starts), style = MaterialTheme.typography.bodySmall)
        if (denied.isNotEmpty()) Text(denied, color = MaterialTheme.colorScheme.error)
    }
    UsbDeviceSettings(preferences, usb, save)
    SettingsPanel(tr(R.string.text_shared_clipboard)) {
        ToggleRow(tr(R.string.text_sync_plain_text), tr(R.string.text_sync_plain_text_between_android_and_niri_while_the_desktop_is_in), preferences.clipboard) {
            save(preferences.copy(clipboard = it))
        }
    }
}

@Composable
private fun AudioRouteChoices(output: Boolean, selected: Int, select: (Int) -> Unit) {
    val context = LocalContext.current
    var devices by remember { mutableStateOf(emptyList<AudioDeviceInfo>()) }
    var defaultMedia by remember { mutableStateOf(emptyList<AudioDeviceInfo>()) }
    DisposableEffect(context, output) {
        val audio = context.getSystemService(AudioManager::class.java)
        fun refresh() {
            devices = if (output) AudioRoutes.outputs(context) else AudioRoutes.inputs(context)
            if (output) defaultMedia = AudioRoutes.defaultMediaOutputs(context)
        }
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
        }
        refresh()
        audio.registerAudioDeviceCallback(callback, android.os.Handler(android.os.Looper.getMainLooper()))
        onDispose { audio.unregisterAudioDeviceCallback(callback) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected == 0, { select(0) }, label = { Text(tr(R.string.text_android_default)) })
        for (device in devices) FilterChip(device.id == selected, { select(device.id) },
            label = { Text(AudioRoutes.label(device)) })
    }
    if (selected != 0 && devices.none { it.id == selected })
        Text(tr(R.string.text_selected_audio_route_disconnected), color = MaterialTheme.colorScheme.error)
    else if (output) {
        if (selected == 0 && defaultMedia.isNotEmpty())
            Text(tr(R.string.text_current_media_route_1, defaultMedia.joinToString("、", transform = AudioRoutes::label)),
                style = MaterialTheme.typography.bodySmall)
        Text(tr(R.string.text_stereo_is_preserved_android_mixes_the_built_in_speaker_array), style = MaterialTheme.typography.bodySmall)
    }
}
