package local.workspace.model

import org.json.JSONArray
import org.json.JSONObject

internal enum class RuntimeMode(val label: String) {
    Auto("自动"), Chroot("Chroot"), PRoot("PRoot")
}
internal enum class DisplayPath(val label: String) {
    DirectSurface("SurfaceControl 直显"), Egl("EGL"), Software("软件输出"), Headless("无窗口"),
    Vulkan("Android Vulkan WSI"), VulkanAhb("Android Vulkan AHB 直显"),
}
internal enum class TouchMode(val label: String) {
    Direct("原生触控"), Pointer("模拟触屏"), Disabled("关闭"), Trackpad("触控板")
}
internal data class ExternalRootfs(val path: String, val user: String, val uid: Int, val home: String,
    val release: GuestRelease? = null)

internal data class Distribution(val id: String, val name: String, val external: ExternalRootfs? = null,
    val release: GuestRelease? = external?.release) {
    val chrootOnly get() = external != null
    fun runtime(requested: RuntimeMode) = if (chrootOnly) RuntimeMode.Chroot else requested
}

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
) {
    val dimensions: Pair<Int, Int>?
        get() = resolution.takeUnless { it == "native" }?.split('x')?.let { it[0].toInt() to it[1].toInt() }

    fun validate(): Settings {
        require(resolution == "native" || Regex("[1-9][0-9]{0,3}x[1-9][0-9]{0,3}").matches(resolution)) {
            "分辨率使用 native 或 WIDTHxHEIGHT"
        }
        require(dimensions?.let { (w, h) -> w <= 8192 && h <= 8192 } != false)
        require(refreshHz in 24..240 && frameCapHz in 0..240 && buffers in 2..8) { "刷新率或缓冲数量超出范围" }
        require(keyMap.entries.all { (from, to) -> from in 1..767 && to in 0..767 }) { "扫描码超出范围" }
        require(androidKeyMap.all { (from, to) -> from in 1..65535 && to in 0..767 }) { "Android 键码超出范围" }
        require(displayModeId >= 0 && benchmarkSeconds in 1..300) { "Android 显示模式或测试时长无效" }
        require(statisticsSeconds in 0..60) { "帧统计间隔须为 0 至 60 秒" }
        require(mesaPackage.isEmpty() || mesaPackage.matches(Regex("[0-9a-f]{64}"))) { "驱动包 ID 无效" }
        require(guestEnvironment.all { (name, value) ->
            Regex("[A-Za-z_][A-Za-z_0-9]*").matches(name) && !value.contains('\u0000')
        }) { "客体环境变量名称或内容无效" }
        require(guestHome.startsWith('/') && niriProgram.startsWith('/') && listOf(niriConfig, panvkIcd, mesaEglVendor).all {
            it.isEmpty() || it.startsWith('/')
        }) { "请使用客体内的绝对路径" }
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
    }

    companion object {
        fun decode(json: JSONObject): Settings {
            require(json.optInt("schema", 1) == 1) { "不支持此 Workspace 配置版本" }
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
            ).validate()
        }
    }
}
