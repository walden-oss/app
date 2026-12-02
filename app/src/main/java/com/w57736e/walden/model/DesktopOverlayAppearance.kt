package com.w57736e.walden.model

import org.json.JSONObject

internal val defaultDesktopShortcuts = TerminalShortcutPreferences(
    hideWithHardware = false,
    keys = TerminalShortcutPreferences().keys.toMutableList().apply {
        add(4, TerminalShortcut("shift", "Shift", TerminalChord(modifiers = TerminalModifier.Shift.mask)))
        add(5, TerminalShortcut("super", "Super", TerminalChord(modifiers = TerminalModifier.Super.mask)))
    },
)

internal val ToolbarEdge.corner get() = when (this) {
    ToolbarEdge.Left -> StatisticsPosition.TopLeft
    ToolbarEdge.Bottom -> StatisticsPosition.BottomRight
    ToolbarEdge.Top, ToolbarEdge.Right -> StatisticsPosition.TopRight
}

internal data class DesktopOverlayAppearance(
    val handleCorner: StatisticsPosition? = null,
    val shortcutsCorner: StatisticsPosition = StatisticsPosition.BottomLeft,
    val handlePlacement: OverlayPlacement? = null,
    val shortcutsPlacement: OverlayPlacement? = null,
    val snapToEdge: Boolean = true,
    val iconRevision: String = "",
    val shareTerminalShortcuts: Boolean = true,
    val shortcuts: TerminalShortcutPreferences = defaultDesktopShortcuts,
) {
    fun encode() = JSONObject().put("handleCorner", handleCorner?.name)
        .put("shortcutsCorner", shortcutsCorner.name).put("iconRevision", iconRevision)
        .put("shareTerminalShortcuts", shareTerminalShortcuts).put("shortcuts", shortcuts.encode())
        .put("handlePlacement", handlePlacement?.encode()).put("shortcutsPlacement", shortcutsPlacement?.encode())
        .put("snapToEdge", snapToEdge)

    companion object {
        fun decode(json: JSONObject?) = if (json == null) DesktopOverlayAppearance() else DesktopOverlayAppearance(
            handleCorner = StatisticsPosition.entries.firstOrNull { it.name == json.optString("handleCorner") },
            shortcutsCorner = StatisticsPosition.entries.firstOrNull { it.name == json.optString("shortcutsCorner") }
                ?: StatisticsPosition.BottomLeft,
            handlePlacement = OverlayPlacement.decode(json.optJSONObject("handlePlacement")),
            shortcutsPlacement = OverlayPlacement.decode(json.optJSONObject("shortcutsPlacement")),
            snapToEdge = json.optBoolean("snapToEdge", true),
            iconRevision = json.optString("iconRevision").take(64),
            shareTerminalShortcuts = json.optBoolean("shareTerminalShortcuts", true),
            shortcuts = TerminalShortcutPreferences.decode(json.optJSONObject("shortcuts"), defaultDesktopShortcuts),
        )
    }

    fun shortcutKeys(terminal: TerminalShortcutPreferences) = if (shareTerminalShortcuts) terminal else shortcuts
}
