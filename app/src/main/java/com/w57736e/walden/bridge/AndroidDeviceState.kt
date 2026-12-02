package com.w57736e.walden.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Network
import android.net.NetworkRequest
import android.net.LinkProperties
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.BatteryManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.Inet6Address
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

internal class AndroidDeviceState(
    private val context: Context,
    private val privilegedSnapshot: (wifi: Boolean, bluetooth: Boolean) -> JSONObject,
) : AutoCloseable {
    private val diagnosticsExecutor = Executors.newSingleThreadExecutor()
    private data class DiagnosticRequest(val wifi: Network?, val bluetooth: Boolean)
    private data class Diagnostics(val request: DiagnosticRequest, val data: JSONObject)
    @Volatile private var diagnostics: Diagnostics? = null
    @Volatile private var sampling = false
    private var sampledAt = -10_000L
    private val salt = ByteArray(16).also(SecureRandom()::nextBytes)

    private val network = context.getSystemService(ConnectivityManager::class.java)
    private val wifiInfo = ConcurrentHashMap<Network, WifiInfo>()
    private val callback = object : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
        override fun onCapabilitiesChanged(link: Network, capabilities: NetworkCapabilities) {
            (capabilities.transportInfo as? WifiInfo)?.let { wifiInfo[link] = it }
        }
        override fun onLost(link: Network) { wifiInfo.remove(link) }
    }
    private val tracking = runCatching {
        network.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
    }.isSuccess

    override fun close() {
        if (tracking) runCatching { network.unregisterNetworkCallback(callback) }
        diagnosticsExecutor.shutdownNow()
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun snapshot(): JSONObject {
        val wifi = context.getSystemService(WifiManager::class.java)
        val current = network.activeNetwork
        val internet = current?.let(network::getNetworkCapabilities)
        val target = (listOfNotNull(current) + network.allNetworks).distinct()
            .firstOrNull { network.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        val link = target?.let(network::getNetworkCapabilities)
        val wireless = JSONObject().put("available", wifi != null).put("enabled", wifi?.isWifiEnabled ?: false)
            .put("connected", link != null).put("permission", has(Manifest.permission.ACCESS_FINE_LOCATION))
            .put("validated", link?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
        val summary = JSONObject().put("online", internet != null)
            .put("validated", internet?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
            .put("wifiDefault", internet?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true)
        val info = target?.let(wifiInfo::get) ?: (link?.transportInfo as? WifiInfo)
        val details = if (link != null && has(Manifest.permission.ACCESS_FINE_LOCATION))
            runCatching { wifi?.connectionInfo }.getOrNull() else null
        target?.let(network::getLinkProperties)?.let { properties ->
            properties.interfaceName?.let { wireless.put("interface", it) }
            wireless.put("ip4", ipDetails(properties, ipv6 = false))
            wireless.put("ip6", ipDetails(properties, ipv6 = true))
        }
        if (info != null || details != null) {
            val primary = info ?: checkNotNull(details)
            if (primary.rssi in -125..0) wireless.put("rssiDbm", primary.rssi)
            if (primary.frequency > 0) wireless.put("frequencyMHz", primary.frequency)
            if (primary.linkSpeed > 0) wireless.put("linkSpeedMbps", primary.linkSpeed)
            sequenceOf(primary.ssid, details?.ssid).filterNotNull().map { it.removeSurrounding("\"") }
                .firstOrNull { it.isNotBlank() && it != "<unknown ssid>" }?.let { wireless.put("ssid", it) }
            sequenceOf(primary.bssid, details?.bssid).filterNotNull().firstOrNull {
                it != "02:00:00:00:00:00" && mac.matches(it)
            }?.let { wireless.put("bssid", it.uppercase()) }
            val security = primary.currentSecurityType.takeIf { it >= 0 } ?: details?.currentSecurityType
            if (security != null && security >= 0) wireless.put("security", security)
        }

        if (wireless.getBoolean("enabled") && wireless.getBoolean("permission")) {
            val scans = runCatching { wifi.scanResults }.getOrDefault(emptyList())
            val entries = JSONArray()
            scans.asSequence().sortedByDescending { it.level }.distinctBy { it.BSSID }
                .filter { mac.matches(it.BSSID.orEmpty()) && !it.SSID.isNullOrBlank() }.take(32).forEach {
                    entries.put(JSONObject().put("ssid", it.SSID).put("bssid", it.BSSID.uppercase())
                        .put("rssiDbm", it.level.coerceIn(-125, 0)).put("frequencyMHz", it.frequency)
                        .put("securityTypes", JSONArray(it.securityTypes.toList()))
                        .put("lastSeenMs", it.timestamp / 1000))
                }
            wireless.put("accessPoints", entries)
            scans.maxOfOrNull { it.timestamp / 1000 }?.let { wireless.put("scanMs", it) }
        }

        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        val profiles = JSONArray()
        val devices = JSONArray()
        val bluetooth = JSONObject().put("available", adapter != null).put("connectedAudioProfiles", profiles)
            .put("devices", devices)
        val granted = has(Manifest.permission.BLUETOOTH_CONNECT)
        bluetooth.put("permission", granted)
        if (adapter != null && granted) {
            bluetooth.put("state", when (runCatching { adapter.state }.getOrNull()) {
                BluetoothAdapter.STATE_ON -> "on"
                BluetoothAdapter.STATE_TURNING_ON -> "turning-on"
                BluetoothAdapter.STATE_TURNING_OFF -> "turning-off"
                else -> "off"
            })
            val supported = listOf("a2dp" to BluetoothProfile.A2DP, "headset" to BluetoothProfile.HEADSET,
                "hearing-aid" to BluetoothProfile.HEARING_AID, "le-audio" to BluetoothProfile.LE_AUDIO)
            for ((name, profile) in supported) {
                if (runCatching { adapter.getProfileConnectionState(profile) }.getOrNull() == BluetoothProfile.STATE_CONNECTED)
                    profiles.put(name)
            }
            val connectedGatt = runCatching {
                context.getSystemService(BluetoothManager::class.java).getConnectedDevices(BluetoothProfile.GATT).toSet()
            }.getOrDefault(emptySet())
            val bonded = runCatching { adapter.bondedDevices }.getOrDefault(emptySet())
            for (device in (bonded + connectedGatt).sortedBy { it.address }.take(128)) {
                val connected = device in connectedGatt || if (Build.VERSION.SDK_INT >= 37) runCatching {
                    device.isConnected(BluetoothDevice.TRANSPORT_BREDR) || device.isConnected(BluetoothDevice.TRANSPORT_LE)
                }.getOrDefault(false) else false
                val digest = MessageDigest.getInstance("SHA-256").digest(salt + device.address.toByteArray())
                val id = (byteArrayOf(2) + digest.take(5).toByteArray()).joinToString(":") { "%02X".format(it) }
                val label = (runCatching { device.alias ?: device.name }.getOrNull() ?: "Android Bluetooth device")
                    .filterNot(Char::isISOControl).take(80)
                devices.put(JSONObject().put("id", id).put("name", label).put("connected", connected)
                    .put("paired", device in bonded))
            }
        }

        val needsWifi = link != null && !wireless.has("ssid")
        val needsBluetooth = adapter != null && !granted
        if (needsWifi || needsBluetooth) {
            val request = DiagnosticRequest(target.takeIf { needsWifi }, needsBluetooth)
            val cached = diagnostics?.takeIf { it.request == request }?.data
            val now = SystemClock.elapsedRealtime()
            if (!sampling && now - sampledAt >= (if (cached == null || cached.length() == 0) 2500 else 10_000)) {
                sampling = true
                sampledAt = now
                if (runCatching {
                    diagnosticsExecutor.execute {
                        try {
                            diagnostics = Diagnostics(request, privilegedSnapshot(needsWifi, needsBluetooth))
                        } finally {
                            sampling = false
                        }
                    }
                }.isFailure) sampling = false
            }
            if (needsWifi) cached?.optJSONObject("wifi")?.let { fallback ->
                for (key in fallback.keys()) if (!wireless.has(key)) wireless.put(key, fallback.get(key))
            }
            if (needsBluetooth && cached?.has("bluetoothState") == true)
                bluetooth.put("state", cached.getString("bluetoothState"))
        } else {
            diagnostics = null
            sampledAt = -10_000L
        }

        val usb = JSONArray()
        context.getSystemService(UsbManager::class.java)?.deviceList?.values?.sortedBy { it.deviceId }?.forEach {
            usb.put(JSONObject().put("vendorId", it.vendorId).put("productId", it.productId)
                .put("class", it.deviceClass).put("interfaces", it.interfaceCount))
        }
        val audio = JSONObject().put("outputs", audioRoutes(AudioRoutes.outputs(context)))
            .put("inputs", audioRoutes(AudioRoutes.inputs(context)))
            .put("defaultMediaOutputs", JSONArray(AudioRoutes.defaultMediaOutputs(context).map { it.id }))
        return JSONObject().put("schema", 1).put("wifi", wireless).put("network", summary)
            .put("bluetooth", bluetooth).put("power", battery()).put("usb", usb).put("audio", audio)
    }

    private fun ipDetails(link: LinkProperties, ipv6: Boolean): JSONObject {
        val addresses = JSONArray()
        for (address in link.linkAddresses) {
            if (ipv6 && address.address is Inet6Address || !ipv6 && address.address is Inet4Address)
                addresses.put(JSONObject().put("address", address.address.hostAddress?.substringBefore('%'))
                    .put("prefix", address.prefixLength))
        }
        val gateway = link.routes.firstOrNull {
            it.isDefaultRoute && (if (ipv6) it.gateway is Inet6Address else it.gateway is Inet4Address)
        }?.gateway?.hostAddress?.substringBefore('%')
        return JSONObject().put("addresses", addresses).put("gateway", gateway)
    }

    private fun battery(): JSONObject {
        val sticky = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return JSONObject()
        val status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
        return JSONObject().put("present", sticky.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false))
            .put("plugged", sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
            .put("status", status).put("voltageMv", sticky.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0))
            .put("temperatureDeciC", sticky.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0))
            .apply { if (level >= 0 && scale > 0) put("percentage", level * 100.0 / scale) }
    }

    private fun audioRoutes(routes: List<android.media.AudioDeviceInfo>) = JSONArray().apply {
        for (route in routes) put(JSONObject().put("id", route.id).put("type", route.type)
            .put("name", AudioRoutes.label(route)).put("channels", JSONArray(route.channelCounts.toList())))
    }

    private val mac = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")

    private fun has(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
