package com.w57736e.walden.bridge

import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Read-only platform diagnostics. The result excludes adapter identifiers and command output. */
internal object RadioDiagnostics {
    fun snapshot(wifi: Boolean, bluetooth: Boolean, root: Boolean = false): JSONObject {
        val result = JSONObject()
        if (wifi) {
            val fields = read(root, "/system/bin/cmd", "wifi", "status")
                .lineSequence().firstOrNull { it.trimStart().startsWith("WifiInfo: SSID:") }
                ?.substringAfter("SSID:") ?: ""
            val status = JSONObject()
            val ssid = fields.substringBefore(", BSSID:", "").trim().removeSurrounding("\"")
            if (ssid.isNotBlank() && ssid != "<unknown ssid>" && ssid != "null")
                status.put("ssid", ssid)
            val bssid = field(fields, "BSSID")
            if (address.matches(bssid) && bssid != "02:00:00:00:00:00")
                status.put("bssid", bssid.uppercase())
            field(fields, "RSSI").toIntOrNull()?.takeIf { it in -125..0 }?.let { status.put("rssiDbm", it) }
            field(fields, "Link speed").substringBefore(' ').toIntOrNull()?.takeIf { it > 0 }
                ?.let { status.put("linkSpeedMbps", it) }
            field(fields, "Frequency").substringBefore(' ').toIntOrNull()?.takeIf { it > 0 }
                ?.let { status.put("frequencyMHz", it) }
            field(fields, "Security type").toIntOrNull()?.takeIf { it >= 0 }?.let { status.put("security", it) }
            if (status.length() != 0) result.put("wifi", status)
        }
        if (bluetooth) {
            val state = read(root, "/system/bin/dumpsys", "-t", "1", "bluetooth_manager")
                .lineSequence().mapNotNull { bluetoothState.matchEntire(it)?.groupValues?.get(1) }
                .firstOrNull()
            val mapped = when (state) {
                "ON" -> "on"
                "OFF" -> "off"
                "TURNING_ON" -> "turning-on"
                "TURNING_OFF" -> "turning-off"
                else -> null
            }
            if (mapped != null) result.put("bluetoothState", mapped)
        }
        return result
    }

    private fun field(value: String, name: String) = value.substringAfter(", $name: ", "").substringBefore(',').trim()
    private val address = Regex("(?i)([a-f0-9]{2}:){5}[a-f0-9]{2}")
    private val bluetoothState = Regex("\\s*State:\\s+([A-Z_]+)\\s*")

    private fun read(root: Boolean, vararg command: String): String = runCatching {
        val args = listOf("/system/bin/timeout", "1") + command
        // Every argument is a literal controlled by the caller above.
        val process = ProcessBuilder(if (root) listOf("/system/bin/su", "-c", args.joinToString(" ")) else args)
            .redirectErrorStream(true).start()
        try {
            process.outputStream.close()
            process.inputStream.bufferedReader().useLines { it.take(16).joinToString("\n") }
        } finally {
            if (!process.waitFor(100, TimeUnit.MILLISECONDS)) process.destroyForcibly()
        }
    }.getOrDefault("")
}
