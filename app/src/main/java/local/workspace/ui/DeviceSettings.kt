package local.workspace.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import local.workspace.model.DevicePreferences

@Composable
internal fun DeviceSettings(preferences: DevicePreferences, save: (DevicePreferences) -> Unit) {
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
        ToggleRow("接入 Noctalia 5", "启用 Android Wi‑Fi and Bluetooth 插件，保留原有状态栏布局", preferences.noctalia) {
            save(preferences.copy(noctalia = it))
        }
        if (!bluetoothAllowed) TextButton(onClick = { bluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT) }) {
            Text("授权读取蓝牙状态")
        }
    }
    SettingsPanel("音频与相机") {
        ToggleRow("扬声器", "Android 音频输出。启用后可在客体选择 Workspace PipeWire 输出", preferences.speaker) {
            save(preferences.copy(speaker = it))
        }
        HorizontalDivider()
        ToggleRow("麦克风", "桌面在前台时可用，启用后客体可选择 Workspace PipeWire 输入", preferences.microphone) {
            if (!it) save(preferences.copy(microphone = false))
            else microphone.launch(Manifest.permission.RECORD_AUDIO)
        }
        HorizontalDivider()
        ToggleRow("相机", "通过会话 IPC 捕获 JPEG 或 MJPEG", preferences.camera) {
            if (!it) save(preferences.copy(camera = false))
            else camera.launch(Manifest.permission.CAMERA)
        }
        Text("更改在下次启动桌面时生效。", style = MaterialTheme.typography.bodySmall)
        if (denied.isNotEmpty()) Text(denied, color = MaterialTheme.colorScheme.error)
    }
    UsbDeviceSettings(preferences.usbDevice) { save(preferences.copy(usbDevice = it)) }
    SettingsPanel("共享剪贴板") {
        ToggleRow("同步纯文本", "桌面在前台时双向同步 Android 与 Niri，过滤受保护内容", preferences.clipboard) {
            save(preferences.copy(clipboard = it))
        }
    }
}
