package local.workspace.model

import org.json.JSONObject

internal enum class ThemeMode { Auto, Light, Dark }
internal enum class ThemePalette { Workspace, Wallpaper, Indigo, Teal, Ochre, Rose }
internal enum class ThemeTone { TonalSpot, Neutral, Vibrant, Expressive, Fidelity, Content, Monochrome, Rainbow, FruitSalad }
internal enum class ThemeColorSpec { Material2021, Material2025 }

internal data class Appearance(
    val mode: ThemeMode = ThemeMode.Auto,
    val palette: ThemePalette = ThemePalette.Workspace,
    val tone: ThemeTone = ThemeTone.TonalSpot,
    val terminalFont: String = "",
    val interfaceFont: String = "",
    val colorSpec: ThemeColorSpec = ThemeColorSpec.Material2025,
    val terminalColors: TerminalColorMode = TerminalColorMode.Classic,
    val customTerminalPalette: TerminalPalette? = null,
) {
    fun encode() = JSONObject().put("mode", mode.name).put("palette", palette.name)
        .put("terminalColors", terminalColors.name).put("customTerminalPalette", customTerminalPalette?.encode())
        .put("colorSpec", colorSpec.name).put("tone", tone.name).put("terminalFont", terminalFont).put("interfaceFont", interfaceFont)

    companion object {
        fun decode(json: JSONObject) = Appearance(
            ThemeMode.entries.firstOrNull { it.name == json.optString("mode") } ?: ThemeMode.Auto,
            ThemePalette.entries.firstOrNull { it.name == json.optString("palette") } ?: ThemePalette.Workspace,
            when (val tone = json.optString("tone")) {
                "Soft" -> ThemeTone.Neutral
                "Vivid" -> ThemeTone.Vibrant
                else -> ThemeTone.entries.firstOrNull { it.name == tone } ?: ThemeTone.TonalSpot
            },
            json.optString("terminalFont"), json.optString("interfaceFont"),
            ThemeColorSpec.entries.firstOrNull { it.name == json.optString("colorSpec") } ?: ThemeColorSpec.Material2025,
            TerminalColorMode.entries.firstOrNull { it.name == json.optString("terminalColors") } ?: TerminalColorMode.Classic,
            json.optJSONObject("customTerminalPalette")?.let(TerminalPalette::decode),
        )
    }
}
