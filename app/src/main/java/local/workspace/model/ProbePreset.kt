package local.workspace.model

import org.json.JSONObject

/** Compatibility for source Probe settings that have equivalents in Workspace. */
internal class ProbePreset(encoded: String) {
    private val json = JSONObject(encoded)
    val label: String get() = json.optString("name", "Probe")

    fun applyTo(current: Settings): Settings {
        val requestedHz = json.optDouble("output.android_hz", 0.0).toInt()
        val touch = if (json.has("input.touch_mouse"))
            if (json.optBoolean("input.touch_mouse")) TouchMode.Pointer else TouchMode.Direct
        else current.touch
        return current.copy(
            resolution = json.optString("output.resolution", current.resolution),
            refreshHz = requestedHz.takeIf { it in 24..240 } ?: current.refreshHz,
            frameCapHz = json.optInt("output.cap_hz", current.frameCapHz),
            fullscreen = json.optBoolean("output.fullscreen", current.fullscreen),
            hdr = json.optBoolean("output.hdr", current.hdr),
            acquireFence = json.optBoolean("buffers.ahb_acquire_fence", current.acquireFence),
            buffers = json.optInt("benchmark.buffers", current.buffers).coerceIn(2, 8),
            displayModeId = json.optInt("output.android_mode_id", current.displayModeId),
            benchmarkSeconds = json.optInt("benchmark.seconds", current.benchmarkSeconds).coerceIn(1, 300),
            touch = touch,
        ).validate()
    }
}
