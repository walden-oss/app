package com.w57736e.walden.model

import com.w57736e.walden.R
import com.w57736e.walden.tr

import org.json.JSONObject

internal enum class DesktopOrientation(private val caption: () -> String) {
    Auto({ tr(R.string.text_auto) }), Landscape({ tr(R.string.text_landscape) }), Portrait({ tr(R.string.text_portrait) });
    val label get() = caption()
}
internal enum class DesktopPresentation(private val title: Int) {
    Fit(R.string.desktop_present_fit), Fill(R.string.desktop_present_fill), Pixels(R.string.desktop_present_pixels);
    val label get() = tr(title)
}
internal enum class ToolbarEdge(private val caption: () -> String) {
    Top({ tr(R.string.text_top) }), Bottom({ tr(R.string.text_bottom) }), Left({ tr(R.string.text_left) }), Right({ tr(R.string.text_right) });
    val label get() = caption()
}
internal enum class PointerAxes(private val caption: () -> String) {
    Normal({ tr(R.string.text_standard) }), InvertY({ tr(R.string.text_invert_y_axis) }), Swap({ tr(R.string.text_swap_axes) });
    val label get() = caption()
}

internal enum class DesktopBackAction(private val caption: () -> String) {
    Backspace({ tr(R.string.desktop_back_backspace) }),
    Escape({ tr(R.string.desktop_back_escape) }),
    Keyboard({ tr(R.string.desktop_back_keyboard) }),
    Ignore({ tr(R.string.desktop_back_ignore) });

    val label get() = caption()
}

internal data class DesktopPreferences(
    val keepAwake: Boolean = true,
    val avoidCutout: Boolean = false,
    val followWindow: Boolean? = null,
    val presentation: DesktopPresentation = DesktopPresentation.Fit,
    val orientation: DesktopOrientation = DesktopOrientation.Auto,
    val invertScroll: Boolean = false,
    val tapToMove: Boolean = true,
    val pointerCapture: Boolean = false,
    val pointerSpeed: Int = 100,
    val pointerAxes: PointerAxes = PointerAxes.Normal,
    val stylusAsMouse: Boolean = false,
    val stylusBarrelClick: Boolean = true,
    val preferScanCodes: Boolean = true,
    val ignoreGamepad: Boolean = false,
    val pauseShortcutsWithEsc: Boolean = false,
    val controlsEnabled: Boolean = true,
    val rememberOverlays: Boolean = true,
    val toolbarEnabled: Boolean = true,
    val toolbarInitiallyVisible: Boolean = false,
    val toolbarEdge: ToolbarEdge = ToolbarEdge.Top,
    val handleIdleOpacity: Int = 35,
    val renderScale: Int = 100,
    val outputScale: Int = 0,
    val showLaunchLog: Boolean = false,
    val backAction: DesktopBackAction = DesktopBackAction.Backspace,
    val doubleBackMillis: Int = 350,
    val keyboardWithHardware: Boolean = true,
    val pictureInPicture: Boolean = false,
    val statistics: StatisticsPreferences = StatisticsPreferences(),
) {
    fun encode() = statistics.encodeInto(JSONObject().put("keepAwake", keepAwake).put("avoidCutout", avoidCutout)
        .put("followWindow", followWindow).put("presentation", presentation.name).put("orientation", orientation.name).put("invertScroll", invertScroll)
        .put("tapToMove", tapToMove).put("pointerCapture", pointerCapture).put("pointerSpeed", pointerSpeed)
        .put("pointerAxes", pointerAxes.name).put("stylusAsMouse", stylusAsMouse).put("stylusBarrelClick", stylusBarrelClick)
        .put("preferScanCodes", preferScanCodes).put("ignoreGamepad", ignoreGamepad)
        .put("pauseShortcutsWithEsc", pauseShortcutsWithEsc).put("controlsEnabled", controlsEnabled)
        .put("rememberOverlays", rememberOverlays).put("toolbarEnabled", toolbarEnabled)
        .put("toolbarInitiallyVisible", toolbarInitiallyVisible)
        .put("toolbarEdge", toolbarEdge.name).put("handleIdleOpacity", handleIdleOpacity)
        .put("showLaunchLog", showLaunchLog).put("outputScale", outputScale).put("renderScale", renderScale).put("backAction", backAction.name).put("doubleBackMillis", doubleBackMillis)
        .put("keyboardWithHardware", keyboardWithHardware)
        .put("pictureInPicture", pictureInPicture))

    companion object {
        fun decode(json: JSONObject?) = if (json == null) DesktopPreferences() else DesktopPreferences(
            keepAwake = json.optBoolean("keepAwake", true),
            avoidCutout = json.optBoolean("avoidCutout"),
            followWindow = if (json.has("followWindow") && !json.isNull("followWindow")) json.optBoolean("followWindow") else null,
            presentation = DesktopPresentation.entries.firstOrNull { it.name == json.optString("presentation") }
                ?: DesktopPresentation.Fit,
            orientation = DesktopOrientation.entries.firstOrNull { it.name == json.optString("orientation") }
                ?: DesktopOrientation.Auto,
            invertScroll = json.optBoolean("invertScroll"),
            tapToMove = json.optBoolean("tapToMove", true),
            pointerCapture = json.optBoolean("pointerCapture"),
            pointerSpeed = json.optInt("pointerSpeed", 100).coerceIn(25, 300),
            pointerAxes = PointerAxes.entries.firstOrNull { it.name == json.optString("pointerAxes") } ?: PointerAxes.Normal,
            stylusAsMouse = json.optBoolean("stylusAsMouse"),
            stylusBarrelClick = json.optBoolean("stylusBarrelClick", true),
            preferScanCodes = json.optBoolean("preferScanCodes", true),
            ignoreGamepad = json.optBoolean("ignoreGamepad"),
            pauseShortcutsWithEsc = json.optBoolean("pauseShortcutsWithEsc"),
            controlsEnabled = json.optBoolean("controlsEnabled", true),
            rememberOverlays = json.optBoolean("rememberOverlays", true),
            toolbarEnabled = json.optBoolean("toolbarEnabled", true),
            toolbarInitiallyVisible = json.optBoolean("toolbarInitiallyVisible"),
            toolbarEdge = ToolbarEdge.entries.firstOrNull { it.name == json.optString("toolbarEdge") } ?: ToolbarEdge.Top,
            handleIdleOpacity = json.optInt("handleIdleOpacity", 35).coerceIn(20, 75),
            showLaunchLog = json.optBoolean("showLaunchLog"),
            outputScale = json.optInt("outputScale").takeIf { it in 50..400 } ?: 0,
            renderScale = json.optInt("renderScale", 100).coerceIn(30, 300),
            backAction = DesktopBackAction.entries.firstOrNull { it.name == json.optString("backAction") }
                ?: if (json.optBoolean("backShowsKeyboard")) DesktopBackAction.Keyboard else DesktopBackAction.Backspace,
            doubleBackMillis = json.optInt("doubleBackMillis", 350).coerceIn(200, 900),
            keyboardWithHardware = json.optBoolean("keyboardWithHardware", true),
            pictureInPicture = json.optBoolean("pictureInPicture"),
            statistics = StatisticsPreferences.decode(json),
        )
    }
}
