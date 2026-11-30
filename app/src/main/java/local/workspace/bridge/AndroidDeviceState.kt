package local.workspace.bridge

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import org.json.JSONArray
import org.json.JSONObject

internal class AndroidDeviceState(private val context: Context) {
    @Suppress("DEPRECATION")
    fun snapshot(): JSONObject {
        val network = context.getSystemService(ConnectivityManager::class.java)
        val wifi = context.getSystemService(WifiManager::class.java)
        val link = sequenceOf(network.activeNetwork).filterNotNull().plus(network.allNetworks.asSequence())
            .mapNotNull(network::getNetworkCapabilities).firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
        val wireless = JSONObject().put("enabled", wifi?.isWifiEnabled ?: false)
            .put("connected", link != null)
            .put("validated", link?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
        val info = link?.transportInfo as? WifiInfo
        if (info != null && info.rssi in -125..0) wireless.put("rssiDbm", info.rssi)

        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        val bluetooth = JSONObject().put("available", adapter != null)
        val granted = has(Manifest.permission.BLUETOOTH_CONNECT)
        bluetooth.put("permission", granted)
        if (adapter != null && granted) runCatching {
            bluetooth.put("state", when (adapter.state) {
                BluetoothAdapter.STATE_ON -> "on"
                BluetoothAdapter.STATE_TURNING_ON -> "turning-on"
                BluetoothAdapter.STATE_TURNING_OFF -> "turning-off"
                else -> "off"
            })
            val profiles = JSONArray()
            val supported = listOf("a2dp" to BluetoothProfile.A2DP, "headset" to BluetoothProfile.HEADSET,
                "hearing-aid" to BluetoothProfile.HEARING_AID, "le-audio" to BluetoothProfile.LE_AUDIO)
            for ((name, profile) in supported) {
                if (adapter.getProfileConnectionState(profile) == BluetoothProfile.STATE_CONNECTED) profiles.put(name)
            }
            bluetooth.put("connectedAudioProfiles", profiles)
        }

        val usb = JSONArray()
        context.getSystemService(UsbManager::class.java)?.deviceList?.values?.sortedBy { it.deviceId }?.forEach {
            usb.put(JSONObject().put("vendorId", it.vendorId).put("productId", it.productId)
                .put("class", it.deviceClass).put("interfaces", it.interfaceCount))
        }
        return JSONObject().put("schema", 1).put("wifi", wireless).put("bluetooth", bluetooth).put("usb", usb)
    }

    fun has(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
