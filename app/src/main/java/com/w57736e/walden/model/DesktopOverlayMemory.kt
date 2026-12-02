package com.w57736e.walden.model

import org.json.JSONObject

internal data class DesktopOverlayMemory(
    val controlsOpen: Boolean? = null,
    val shortcutsVisible: Boolean? = null,
    val statisticsVisible: Boolean? = null,
    val handle: OverlayPlacement? = null,
    val shortcuts: OverlayPlacement? = null,
    val statistics: OverlayPlacement? = null,
) {
    fun encode() = JSONObject()
        .put("controlsOpen", controlsOpen).put("shortcutsVisible", shortcutsVisible)
        .put("statisticsVisible", statisticsVisible)
        .put("handle", handle?.encode()).put("shortcuts", shortcuts?.encode())
        .put("statistics", statistics?.encode())

    companion object {
        fun decode(json: JSONObject): DesktopOverlayMemory {
            fun flag(key: String) = json.opt(key) as? Boolean
            fun placement(key: String) = OverlayPlacement.decode(json.optJSONObject(key))
            return DesktopOverlayMemory(flag("controlsOpen"), flag("shortcutsVisible"), flag("statisticsVisible"),
                placement("handle"), placement("shortcuts"), placement("statistics"))
        }
    }
}
