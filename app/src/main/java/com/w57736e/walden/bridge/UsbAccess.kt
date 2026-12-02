package com.w57736e.walden.bridge

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import com.w57736e.walden.model.DevicePreferences
import java.io.Closeable

internal data class UsbEndpoint(val path: String, val label: String, val input: Boolean, val allowed: Boolean)

internal fun UsbDevice.isNativeInput() = deviceClass == UsbConstants.USB_CLASS_HID ||
    interfaceCount > 0 && (0 until interfaceCount).all { getInterface(it).interfaceClass == UsbConstants.USB_CLASS_HID }

internal fun UsbManager.bridgeDevice(preferences: DevicePreferences): UsbDevice? =
    if (preferences.usbAuto) deviceList.values.asSequence().filter { !it.isNativeInput() && hasPermission(it) }
        .maxByOrNull { it.deviceId }
    else deviceList[preferences.usbDevice]

internal class UsbAccess(private val context: Context) : Closeable {
    private val manager = context.getSystemService(UsbManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val permissionAction = "${context.packageName}.USB_BRIDGE_PERMISSION"
    private val asked = mutableSetOf<String>()
    private var pending: String? = null
    private var foreground = false
    private var automatic = false
    val devices = MutableStateFlow<List<UsbEndpoint>>(emptyList())

    private val events = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == permissionAction) pending = null
            refresh()
        }
    }
    private val rescan = object : Runnable {
        override fun run() {
            if (foreground && automatic) {
                refresh()
                handler.postDelayed(this, 1200)
            }
        }
    }

    init {
        context.registerReceiver(events, IntentFilter(permissionAction), Context.RECEIVER_NOT_EXPORTED)
        context.registerReceiver(events, IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, Context.RECEIVER_EXPORTED)
        refresh()
    }

    fun foreground(active: Boolean) {
        if (foreground == active) return
        foreground = active
        if (active) updateScan() else handler.removeCallbacks(rescan)
    }

    fun configure(preferences: DevicePreferences) {
        if (automatic == preferences.usbAuto) return
        automatic = preferences.usbAuto
        if (!automatic) asked.clear()
        updateScan()
    }

    private fun updateScan() {
        handler.removeCallbacks(rescan)
        refresh()
        if (foreground && automatic) handler.postDelayed(rescan, 1200)
    }

    fun refresh() {
        val devices = manager?.deviceList.orEmpty().values.sortedBy { it.deviceId }
        val paths = devices.map { it.deviceName }.toSet()
        asked.retainAll(paths)
        pending?.let { if (it !in paths) pending = null }
        this.devices.value = devices.map { device ->
            UsbEndpoint(device.deviceName, device.productName?.takeIf { it.isNotBlank() }
                ?: "%04x:%04x".format(device.vendorId, device.productId), device.isNativeInput(),
                manager?.hasPermission(device) == true)
        }
        if (foreground && automatic && pending == null) {
            devices.firstOrNull { !it.isNativeInput() && it.deviceName !in asked && manager?.hasPermission(it) == false }
                ?.let { request(it.deviceName) }
        }
    }

    fun request(path: String) {
        if (!foreground || pending != null) return
        val device = manager?.deviceList?.get(path) ?: return
        if (device.isNativeInput() || manager.hasPermission(device)) return
        pending = path
        asked.add(path)
        val result = PendingIntent.getBroadcast(context, device.deviceId, Intent(permissionAction).setPackage(context.packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        runCatching { manager.requestPermission(device, result) }.onFailure { pending = null }
    }

    override fun close() {
        handler.removeCallbacks(rescan)
        context.unregisterReceiver(events)
    }
}
