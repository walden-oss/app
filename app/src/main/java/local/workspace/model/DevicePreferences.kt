package local.workspace.model

import org.json.JSONObject

internal enum class SpeakerMode(val label: String, val setting: Boolean?) {
    Auto("自动", null), Enabled("启用", true), Disabled("关闭", false);

    fun enabledFor(runtime: RuntimeMode) = setting ?: (runtime == RuntimeMode.Chroot)

    companion object {
        fun decode(json: JSONObject) = when {
            json.isNull("speaker") -> Auto
            json.optBoolean("speaker") -> Enabled
            else -> Disabled
        }
    }
}

internal data class DevicePreferences(
    val status: Boolean = true,
    val speaker: SpeakerMode = SpeakerMode.Auto,
    val microphone: Boolean = false,
    val camera: Boolean = false,
    val noctalia: Boolean = true,
    val clipboard: Boolean = false,
    val usbDevice: String = "",
    val audioOutput: Int = 0,
    val audioInput: Int = 0,
) {
    fun encode() = JSONObject().put("status", status).put("speaker", speaker.setting)
        .put("microphone", microphone).put("camera", camera).put("noctalia", noctalia).put("clipboard", clipboard)
        .put("usbDevice", usbDevice)
        .put("audioOutput", audioOutput).put("audioInput", audioInput)

    companion object {
        fun decode(json: JSONObject?) = if (json == null) DevicePreferences() else DevicePreferences(
            json.optBoolean("status", true), SpeakerMode.decode(json), json.optBoolean("microphone"),
            json.optBoolean("camera"), json.optBoolean("noctalia", true), json.optBoolean("clipboard"),
            json.optString("usbDevice").takeIf { it.matches(Regex("/dev/bus/usb/[0-9]+/[0-9]+")) }.orEmpty(),
            json.optInt("audioOutput").coerceAtLeast(0), json.optInt("audioInput").coerceAtLeast(0),
        )
    }
}
