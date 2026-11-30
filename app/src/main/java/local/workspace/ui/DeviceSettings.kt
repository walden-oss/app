package local.workspace.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.unit.dp
import local.workspace.bridge.AudioRoutes
import local.workspace.model.DevicePreferences
import local.workspace.model.SpeakerMode

@Composable
internal fun DeviceSettings(preferences: DevicePreferences, shizuku: String, connectShizuku: () -> Unit,
    save: (DevicePreferences) -> Unit) {
    val context = LocalContext.current
    val current by rememberUpdatedState(preferences)
    val update by rememberUpdatedState(save)
    var denied by remember { mutableStateOf("") }
    var bluetoothAllowed by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
    }
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        bluetoothAllowed = granted
        denied = if (granted) "" else "Android 未授权蓝牙状态"
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) update(current.copy(microphone = true))
        denied = if (granted) "" else "Android 未授权麦克风"
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) update(current.copy(camera = true))
        denied = if (granted) "" else "Android 未授权相机"
    }

    SettingsPanel("Android 状态") {
        ToggleRow("发布 Wi‑Fi、蓝牙和 USB 状态", "会话内只读 IPC，Android 管理连接与开关", preferences.status) {
            save(preferences.copy(status = it))
        }
        HorizontalDivider()
        ToggleRow("接入桌面网络和蓝牙面板", "用只读 D‑Bus 状态接入 Noctalia 的原生界面", preferences.noctalia) {
            save(preferences.copy(noctalia = it))
        }
        if (!bluetoothAllowed) TextButton(onClick = { bluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT) }) {
            Text("授权读取蓝牙状态")
        }
    }
    SettingsPanel("音频与相机") {
        Text("扬声器", style = MaterialTheme.typography.titleSmall)
        Text("自动模式在 Chroot 启用音频输出。PRoot 可手动开启。", style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (mode in SpeakerMode.entries) {
                FilterChip(preferences.speaker == mode, { save(preferences.copy(speaker = mode)) },
                    label = { Text(mode.label) })
            }
        }
        if (preferences.speaker != SpeakerMode.Disabled)
            AudioRouteChoices(true, preferences.audioOutput) { save(preferences.copy(audioOutput = it)) }
        HorizontalDivider()
        ToggleRow("麦克风", "桌面在前台时可用，启用后客体可选择 Workspace PipeWire 输入", preferences.microphone) {
            if (!it) save(preferences.copy(microphone = false))
            else microphone.launch(Manifest.permission.RECORD_AUDIO)
        }
        if (preferences.microphone) AudioRouteChoices(false, preferences.audioInput) { save(preferences.copy(audioInput = it)) }
        HorizontalDivider()
        ToggleRow("相机", "通过会话 IPC 捕获 JPEG 或 MJPEG", preferences.camera) {
            if (!it) save(preferences.copy(camera = false))
            else camera.launch(Manifest.permission.CAMERA)
        }
        Text("更改在下次启动桌面时生效。", style = MaterialTheme.typography.bodySmall)
        if (denied.isNotEmpty()) Text(denied, color = MaterialTheme.colorScheme.error)
    }
    SettingsPanel("PRoot 系统统计") {
        Text(shizuku, style = MaterialTheme.typography.bodyMedium)
        Text("授权 Shizuku 读取 Android CPU、内存与负载计数。", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = connectShizuku) { Text("连接 Shizuku") }
    }
    UsbDeviceSettings(preferences.usbDevice) { save(preferences.copy(usbDevice = it)) }
    SettingsPanel("共享剪贴板") {
        ToggleRow("同步纯文本", "桌面在前台时双向同步 Android 与 Niri，过滤受保护内容", preferences.clipboard) {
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
        FilterChip(selected == 0, { select(0) }, label = { Text("Android 默认") })
        for (device in devices) FilterChip(device.id == selected, { select(device.id) },
            label = { Text(AudioRoutes.label(device)) })
    }
    if (selected != 0 && devices.none { it.id == selected })
        Text("所选音频路由已断开", color = MaterialTheme.colorScheme.error)
    else if (output) {
        if (selected == 0 && defaultMedia.isNotEmpty())
            Text("当前系统媒体路由 · ${defaultMedia.joinToString("、", transform = AudioRoutes::label)}",
                style = MaterialTheme.typography.bodySmall)
        Text("输出保留左、右声道，内置扬声器组由 Android 混音。", style = MaterialTheme.typography.bodySmall)
    }
}
