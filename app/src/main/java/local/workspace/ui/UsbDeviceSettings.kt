package local.workspace.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun UsbDeviceSettings(selected: String, select: (String) -> Unit) {
    val context = LocalContext.current
    val manager = context.getSystemService(UsbManager::class.java) ?: return
    val action = context.packageName + ".USB_BRIDGE_PERMISSION"
    var refresh by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { refresh++ }
        }
        val filter = IntentFilter(action).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    val devices = remember(refresh) { manager.deviceList.values.sortedBy { it.deviceId } }
    SettingsPanel("USB 外设") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected.isEmpty(), { select("") }, label = { Text("关闭") })
            for (device in devices) {
                val label = device.productName ?: "%04x:%04x".format(device.vendorId, device.productId)
                FilterChip(selected == device.deviceName, { select(device.deviceName) }, label = { Text(label) })
            }
        }
        val device = devices.firstOrNull { it.deviceName == selected }
        if (device != null) {
            val authorized = remember(device, refresh) { manager.hasPermission(device) }
            if (!authorized) TextButton(onClick = {
                val request = PendingIntent.getBroadcast(context, device.deviceId,
                    Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE)
                manager.requestPermission(device, request)
            }) { Text("通过 Android 授权此设备") }
            else Text("已授权。客体可在下次会话中领取设备描述符。", style = MaterialTheme.typography.bodySmall)
        } else if (devices.isEmpty()) {
            Text("当前没有枚举到 USB 外设。", style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { refresh++ }) { Text("刷新设备") }
    }
}
