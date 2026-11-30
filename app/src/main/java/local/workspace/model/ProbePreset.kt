package local.workspace.model

import org.json.JSONObject

/** Compatibility for source Probe settings that have equivalents in Workspace. */
internal class ProbePreset(encoded: String) {
    private val json = JSONObject(encoded)
    val label: String get() = json.optString("name", "Probe")
    val isGuest: Boolean get() = json.optString("launch.source", "fedora") == "fedora"
    val program: String get() = json.optString("launch.program", "/usr/bin/niri")
    val niriConfig: String get() = json.optString("launch.niri_config")
    val dbus: Boolean get() = json.optBoolean("launch.dbus", true)
    val mali: Boolean get() = json.optBoolean("launch.mali", false)
    val trace: Boolean get() = json.optBoolean("diagnostics.wayland", false)
    val args: List<String> get() = list("launch.args")

    fun environment(): List<String> = buildList {
        val gl = json.optString("graphics.opengl", "inherit")
        val vulkan = json.optString("graphics.vulkan", "inherit")
        if (gl == "zink") {
            add("MESA_LOADER_DRIVER_OVERRIDE=zink")
            add("GALLIUM_DRIVER=zink")
            add("LIBGL_ALWAYS_SOFTWARE=0")
        } else if (gl in listOf("llvmpipe", "softpipe")) {
            add("GALLIUM_DRIVER=$gl")
            add("LIBGL_ALWAYS_SOFTWARE=1")
        }
        if (vulkan == "lavapipe") add("VK_DRIVER_FILES=/usr/share/vulkan/icd.d/lvp_icd.aarch64.json")
        val mode = json.optString("graphics.present_mode", "inherit")
        if (mode in listOf("fifo", "relaxed", "mailbox", "immediate")) add("MESA_VK_WSI_PRESENT_MODE=$mode")
        when (json.optString("diagnostics.hud")) {
            "vulkan", "mangohud" -> add("MANGOHUD=1")
            "off" -> add("DISABLE_MANGOHUD=1")
        }
        if (trace) add("WAYLAND_DEBUG=1")
        addAll(list("launch.env").filter { ENV.matches(it) })
    }

    private fun list(key: String): List<String> = json.optJSONArray(key)?.let {
        List(it.length()) { i -> it.getString(i) }
    }.orEmpty()

    fun applyTo(current: Settings): Settings {
        val requestedHz = json.optDouble("output.android_hz", 0.0).toInt()
        val touch = if (json.has("input.touch_mouse"))
            if (json.optBoolean("input.touch_mouse")) TouchMode.Pointer else TouchMode.Direct
        else current.touch
        val driver = json.optString("graphics.vulkan", "inherit")
        val renderer = json.optString("launch.renderer", "inherit")
        val legacyIcd = when {
            driver == "panvk-27" || renderer == "zink-panvk-27" -> "/opt/panvk-kbase/27.0.0-devel-20261025/panfrost_icd.aarch64.json"
            driver == "panvk-26" || renderer == "zink-panvk-26" -> "/opt/panvk-kbase/26.3.1/panfrost_icd.aarch64.json"
            else -> current.panvkIcd
        }
        val display = when (json.optString("launch.source")) {
            "apk-shm" -> DisplayPath.Software
            "apk-vulkan" -> if (json.optBoolean("buffers.ahb_surface", true)) DisplayPath.VulkanAhb else DisplayPath.Vulkan
            else -> current.display
        }
        return current.copy(
            display = display,
            resolution = json.optString("output.resolution", current.resolution),
            refreshHz = requestedHz.takeIf { it in 24..240 } ?: current.refreshHz,
            frameCapHz = json.optInt("output.cap_hz", current.frameCapHz),
            fullscreen = json.optBoolean("output.fullscreen", current.fullscreen),
            hdr = json.optBoolean("output.hdr", current.hdr),
            acquireFence = json.optBoolean("buffers.ahb_acquire_fence", current.acquireFence),
            buffers = json.optInt("benchmark.buffers", current.buffers).coerceIn(2, 8),
            displayModeId = json.optInt("output.android_mode_id", current.displayModeId),
            benchmarkSeconds = json.optInt("benchmark.seconds", current.benchmarkSeconds).coerceIn(1, 300),
            statisticsSeconds = if (json.optBoolean("diagnostics.frames", true))
                json.optInt("diagnostics.interval", current.statisticsSeconds).coerceIn(0, 60)
                else 0,
            panvkIcd = json.optString("graphics.icd").ifEmpty { legacyIcd },
            mesaEglVendor = json.optString("graphics.egl_vendor").ifEmpty {
                if (renderer == "zink-panvk-27") "/opt/fedora-chroot/panvk-egl/50_mesa.json" else current.mesaEglVendor
            },
            niriProgram = program.takeIf { isGuest && it.endsWith("/niri") } ?: current.niriProgram,
            niriConfig = niriConfig.takeIf { isGuest && program.endsWith("/niri") && it.isNotEmpty() } ?: current.niriConfig,
            desktopAhb = when (json.optString("graphics.transport")) {
                "piperella-ahb" -> true
                "driver" -> false
                else -> json.optBoolean("buffers.ahb_surface", current.desktopAhb)
            },
            nestedDmaHeap = json.optBoolean("launch.dma_heap", current.nestedDmaHeap),
            touch = touch,
        ).validate()
    }

    private companion object {
        val ENV = Regex("[A-Za-z_][A-Za-z0-9_]*=[^\\u0000]*")
    }
}
