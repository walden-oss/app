package local.workspace.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

internal class AndroidDeviceState(private val context: Context) {
    private val salt = ByteArray(16).also(SecureRandom()::nextBytes)

    @SuppressLint("MissingPermission")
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
        if (info != null) {
            if (info.rssi in -125..0) wireless.put("rssiDbm", info.rssi)
            if (info.frequency > 0) wireless.put("frequencyMHz", info.frequency)
            if (info.linkSpeed > 0) wireless.put("linkSpeedMbps", info.linkSpeed)
            info.ssid?.removeSurrounding("\"")?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
                ?.let { wireless.put("ssid", it) }
        }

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
            val devices = JSONArray()
            for (device in adapter.bondedDevices.sortedBy { it.address }) {
                val connected = if (Build.VERSION.SDK_INT >= 37) runCatching {
                    device.isConnected(BluetoothDevice.TRANSPORT_BREDR) || device.isConnected(BluetoothDevice.TRANSPORT_LE)
                }.getOrDefault(false) else false
                val digest = MessageDigest.getInstance("SHA-256").digest(salt + device.address.toByteArray())
                val id = (byteArrayOf(2) + digest.take(5).toByteArray()).joinToString(":") { "%02X".format(it) }
                val label = (device.alias ?: device.name ?: "Android Bluetooth device")
                    .filterNot(Char::isISOControl).take(80)
                devices.put(JSONObject().put("id", id).put("name", label).put("connected", connected))
            }
            bluetooth.put("devices", devices)
        }

        val usb = JSONArray()
        context.getSystemService(UsbManager::class.java)?.deviceList?.values?.sortedBy { it.deviceId }?.forEach {
            usb.put(JSONObject().put("vendorId", it.vendorId).put("productId", it.productId)
                .put("class", it.deviceClass).put("interfaces", it.interfaceCount))
        }
        val audio = JSONObject().put("outputs", audioRoutes(AudioRoutes.outputs(context)))
            .put("inputs", audioRoutes(AudioRoutes.inputs(context)))
            .put("defaultMediaOutputs", JSONArray(AudioRoutes.defaultMediaOutputs(context).map { it.id }))
        return JSONObject().put("schema", 1).put("wifi", wireless).put("bluetooth", bluetooth).put("usb", usb).put("audio", audio)
    }

    private fun audioRoutes(routes: List<android.media.AudioDeviceInfo>) = JSONArray().apply {
        for (route in routes) put(JSONObject().put("id", route.id).put("type", route.type)
            .put("name", AudioRoutes.label(route)).put("channels", JSONArray(route.channelCounts.toList())))
    }

    fun has(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
