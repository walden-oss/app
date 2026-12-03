package com.w57736e.walden.model

import com.w57736e.walden.R
import com.w57736e.walden.tr
import com.w57736e.walden.preset.GuestConfiguration
import com.w57736e.walden.store.RootfsImage

import org.json.JSONArray
import org.json.JSONObject

internal enum class RuntimeMode(private val caption: () -> String) {
    Auto({ tr(R.string.runtime_mixed) }), Chroot({ "Chroot" }), PRoot({ "PRoot" }),
    Experimental({ tr(R.string.workspace_runtime_experimental) });

    val label get() = caption()
    val rootless get() = this == PRoot || this == Experimental
    val available get() = this == Auto || this == PRoot || GuestArchitecture.host == GuestArchitecture.ARM64
}
internal enum class DisplayPath(private val caption: () -> String) {
    DirectSurface({ tr(R.string.text_surfacecontrol_direct_output) }), Egl({ "EGL" }), Software({ tr(R.string.text_software_output) }), Headless({ tr(R.string.text_headless) }),
    Vulkan({ "Android Vulkan WSI" }), VulkanAhb({ tr(R.string.text_android_vulkan_ahb_direct_output) });
    val label get() = caption()
}
internal enum class TouchMode(private val caption: () -> String) {
    Direct({ tr(R.string.text_direct_touch) }), Pointer({ tr(R.string.text_simulated_touchscreen) }), Disabled({ tr(R.string.text_off) }), Trackpad({ tr(R.string.text_trackpad) });
    val label get() = caption()
}

internal enum class DmaHeapAccess { Auto, Enabled, Disabled }

internal data class ChrootDevices(
    val gpu: Boolean = true,
    val dmaHeap: DmaHeapAccess = DmaHeapAccess.Auto,
    val uncachedDmaHeap: Boolean = false,
) {
    fun encode() = JSONObject().put("gpu", gpu).put("dmaHeap", dmaHeap.name)
        .put("uncachedDmaHeap", uncachedDmaHeap)

    companion object {
        fun decode(record: JSONObject?) = ChrootDevices(
            gpu = record?.optBoolean("gpu", true) ?: true,
            dmaHeap = DmaHeapAccess.entries.firstOrNull { it.name == record?.optString("dmaHeap") } ?: DmaHeapAccess.Auto,
            uncachedDmaHeap = record?.optBoolean("uncachedDmaHeap") ?: false,
        )
    }
}

internal data class GraphicsTuning(
    val frameTimeline: Boolean = false,
    val paceVulkan: Boolean = false,
    val fasterShm: Boolean = false,
    val vulkanDmaBuf: Boolean = false,
    val implicitLinearDmaBuf: Boolean = false,
) {
    // Keep these bits in sync with the Wayland host's GraphicsOption flags.
    val nativeFlags get() = (if (frameTimeline) 1 else 0) or
        (if (fasterShm) 2 else 0) or (if (vulkanDmaBuf) 4 else 0) or
        (if (vulkanDmaBuf && implicitLinearDmaBuf) 8 else 0)

    fun encode() = JSONObject().put("frameTimeline", frameTimeline).put("paceVulkan", paceVulkan)
        .put("fasterShm", fasterShm).put("vulkanDmaBuf", vulkanDmaBuf).put("implicitLinearDmaBuf", implicitLinearDmaBuf)

    companion object {
        fun decode(record: JSONObject?) = GraphicsTuning(
            frameTimeline = record?.optBoolean("frameTimeline") == true,
            paceVulkan = record?.optBoolean("paceVulkan") == true,
            fasterShm = record?.optBoolean("fasterShm") == true,
            vulkanDmaBuf = record?.optBoolean("vulkanDmaBuf") == true,
            implicitLinearDmaBuf = record?.optBoolean("implicitLinearDmaBuf") == true,
        )
    }
}

internal data class ExternalRootfs(val path: String, val user: String, val uid: Int, val home: String,
    val release: GuestRelease? = null)

internal const val defaultGuestUsername = "walden"
private val linuxUsername = Regex("[a-z_][a-z0-9_-]{0,31}")
internal fun validGuestUsername(name: String) = name != "root" && linuxUsername.matches(name)

internal data class GuestAccount(val username: String, val uid: Int, val gid: Int, val home: String)

internal data class Distribution(val id: String, val name: String, val external: ExternalRootfs? = null,
    val release: GuestRelease? = external?.release, val configuration: GuestConfiguration = GuestConfiguration(),
    val image: RootfsImage? = null, val storageId: String = id, val legacyLinks: Boolean = false,
    val architecture: GuestArchitecture? = null, val runtimePin: RuntimeMode? = null,
    val guestUsername: String = defaultGuestUsername, val installRuntimePackages: Boolean = false,
    val detectedScale: Int? = null, val importedImage: Boolean = external != null) {
    val hasNonRootAccount get() = external?.let { it.uid > 0 } ?: guestUsername.isNotEmpty()
    val canOpenUserShell get() = hasNonRootAccount && configuration.launch.showUserShell
    val chrootOnly get() = external != null
    val prootOnly get() = legacyLinks || architecture?.emulator != null
    fun runtime(requested: RuntimeMode) = when {
        chrootOnly -> RuntimeMode.Chroot
        prootOnly -> RuntimeMode.PRoot
        else -> (runtimePin ?: requested).takeIf(RuntimeMode::available) ?: RuntimeMode.PRoot
    }
}

private val resolutionPattern = Regex("[1-9][0-9]{0,3}x[1-9][0-9]{0,3}")
private val driverIdPattern = Regex("[0-9a-f]{64}")
private val environmentNamePattern = Regex("[A-Za-z_][A-Za-z_0-9]*")

internal data class Settings(
    val runtime: RuntimeMode = RuntimeMode.Auto,
    val display: DisplayPath = DisplayPath.DirectSurface,
    val resolution: String = "native",
    val refreshHz: Int = 120,
    val frameCapHz: Int = 0,
    val buffers: Int = 6,
    val acquireFence: Boolean = true,
    val fullscreen: Boolean = true,
    val hdr: Boolean = false,
    val touch: TouchMode = TouchMode.Pointer,
    val keyMap: Map<Int, Int> = emptyMap(),
    val retainedProbeProfiles: List<String> = emptyList(),
    val displayModeId: Int = 0,
    val benchmarkSeconds: Int = 12,
    val niriConfig: String = "",
    val guestHome: String = "/root",
    val panvkIcd: String = "",
    val mesaEglVendor: String = "",
    val startNoctalia: Boolean = true,
    val desktopAhb: Boolean = true,
    val niriProgram: String = "/usr/bin/niri",
    val statisticsSeconds: Int = 2,
    val nestedDmaHeap: Boolean = false,
    val guestEnvironment: Map<String, String> = emptyMap(),
    val androidKeyMap: Map<Int, Int> = emptyMap(),
    val mesaPackage: String = "",
    val devices: DevicePreferences = DevicePreferences(),
    val desktop: DesktopPreferences = DesktopPreferences(),
    val redirectPrivilegedPorts: Boolean = false,
    val guestUsername: String = "",
    val driverCompatibleOnly: Boolean = false,
    val chrootDevices: ChrootDevices = ChrootDevices(),
    val graphicsTuning: GraphicsTuning = GraphicsTuning(),
) {
    val dimensions: Pair<Int, Int>? = resolution.indexOf('x').takeIf { it > 0 }?.let { separator ->
        val width = resolution.substring(0, separator).toIntOrNull()
        val height = resolution.substring(separator + 1).toIntOrNull()
        if (width != null && height != null) width to height else null
    }

    fun validate(): Settings {
        require(guestUsername.isEmpty() || validGuestUsername(guestUsername)) { tr(R.string.guest_username_invalid) }
        require(resolution == "native" || resolutionPattern.matches(resolution)) {
            tr(R.string.text_use_native_or_widthxheight_for_resolution)
        }
        require(dimensions?.let { (w, h) -> w <= 8192 && h <= 8192 } != false)
        require(refreshHz in 24..240 && frameCapHz in 0..240 && buffers in 2..8) { tr(R.string.text_refresh_rate_or_buffer_count_out_of_range) }
        require(keyMap.entries.all { (from, to) -> from in 1..767 && to in 0..767 }) { tr(R.string.text_scan_code_out_of_range) }
        require(androidKeyMap.all { (from, to) -> from in 1..65535 && to in 0..767 }) { tr(R.string.text_android_keycode_out_of_range) }
        require(displayModeId >= 0 && benchmarkSeconds in 1..300) { tr(R.string.text_invalid_android_display_mode_or_test_duration) }
        require(statisticsSeconds in 0..60) { tr(R.string.text_frame_statistics_interval_must_be_0_to_60_seconds) }
        require(mesaPackage.isEmpty() || driverIdPattern.matches(mesaPackage)) { tr(R.string.text_invalid_driver_package_id) }
        require(guestEnvironment.all { (name, value) ->
            environmentNamePattern.matches(name) && !value.contains('\u0000')
        }) { tr(R.string.text_invalid_guest_environment_variable_name_or_value) }
        require(guestHome.startsWith('/') && niriProgram.startsWith('/') && listOf(niriConfig, panvkIcd, mesaEglVendor).all {
            it.isEmpty() || it.startsWith('/')
        }) { tr(R.string.text_use_absolute_paths_inside_the_guest) }
        require(listOf(guestHome, niriConfig, panvkIcd, mesaEglVendor, niriProgram).none { it.any(Char::isISOControl) })
        return this
    }

    fun encode(): JSONObject = JSONObject().apply {
        put("schema", 1)
        put("runtime", runtime.name)
        put("display", display.name)
        put("resolution", resolution)
        put("refreshHz", refreshHz)
        put("frameCapHz", frameCapHz)
        put("buffers", buffers)
        put("acquireFence", acquireFence)
        put("fullscreen", fullscreen)
        put("hdr", hdr)
        put("touch", touch.name)
        put("keyMap", JSONObject(keyMap.mapKeys { it.key.toString() }))
        put("androidKeyMap", JSONObject(androidKeyMap.mapKeys { it.key.toString() }))
        put("probeProfiles", JSONArray(retainedProbeProfiles.map(::JSONObject)))
        put("displayModeId", displayModeId)
        put("benchmarkSeconds", benchmarkSeconds)
        put("niriConfig", niriConfig)
        put("guestHome", guestHome)
        put("panvkIcd", panvkIcd)
        put("mesaEglVendor", mesaEglVendor)
        put("startNoctalia", startNoctalia)
        put("desktopAhb", desktopAhb)
        put("niriProgram", niriProgram)
        put("statisticsSeconds", statisticsSeconds)
        put("nestedDmaHeap", nestedDmaHeap)
        put("guestEnvironment", JSONObject(guestEnvironment))
        put("mesaPackage", mesaPackage)
        put("devices", devices.encode())
        put("desktop", desktop.encode())
        put("redirectPrivilegedPorts", redirectPrivilegedPorts)
        put("guestUsername", guestUsername)
        put("driverCompatibleOnly", driverCompatibleOnly)
        put("chrootDevices", chrootDevices.encode())
        put("graphicsTuning", graphicsTuning.encode())
    }

    companion object {
        fun decode(json: JSONObject): Settings {
            require(json.optInt("schema", 1) == 1) { tr(R.string.text_unsupported_workspace_configuration_version) }
            val keys = json.optJSONObject("keyMap")
            val profiles = json.optJSONArray("probeProfiles")
            val env = json.optJSONObject("guestEnvironment")
            val androidKeys = json.optJSONObject("androidKeyMap")
            return Settings(
                RuntimeMode.valueOf(json.optString("runtime", RuntimeMode.Auto.name)),
                DisplayPath.valueOf(json.optString("display", DisplayPath.DirectSurface.name)),
                json.optString("resolution", "native"), json.optInt("refreshHz", 120),
                json.optInt("frameCapHz"), json.optInt("buffers", 6), json.optBoolean("acquireFence", true),
                json.optBoolean("fullscreen", true), json.optBoolean("hdr"),
                TouchMode.valueOf(json.optString("touch", TouchMode.Pointer.name)),
                keys?.keys()?.asSequence()?.associate { it.toInt() to keys.getInt(it) }.orEmpty(),
                profiles?.let { array -> List(array.length()) { array.getJSONObject(it).toString() } }.orEmpty(),
                json.optInt("displayModeId"), json.optInt("benchmarkSeconds", 12),
                json.optString("niriConfig"), json.optString("guestHome", "/root"),
                json.optString("panvkIcd"), json.optString("mesaEglVendor"),
                json.optBoolean("startNoctalia", true),
                json.optBoolean("desktopAhb", true),
                json.optString("niriProgram", "/usr/bin/niri"),
                json.optInt("statisticsSeconds", 2),
                json.optBoolean("nestedDmaHeap"),
                env?.keys()?.asSequence()?.associateWith { env.getString(it) }.orEmpty(),
                androidKeys?.keys()?.asSequence()?.associate { it.toInt() to androidKeys.getInt(it) }.orEmpty(),
                json.optString("mesaPackage"), DevicePreferences.decode(json.optJSONObject("devices")),
                DesktopPreferences.decode(json.optJSONObject("desktop")),
                json.optBoolean("redirectPrivilegedPorts"),
                json.optString("guestUsername"),
                json.optBoolean("driverCompatibleOnly"),
                ChrootDevices.decode(json.optJSONObject("chrootDevices")),
                GraphicsTuning.decode(json.optJSONObject("graphicsTuning")),
            ).validate()
        }
    }
}
