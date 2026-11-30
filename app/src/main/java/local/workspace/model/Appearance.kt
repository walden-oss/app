package local.workspace.model

import org.json.JSONObject

internal enum class ThemeMode { Auto, Light, Dark }
internal enum class ThemePalette { Workspace, Wallpaper, Indigo, Teal, Ochre, Rose }
internal enum class ThemeTone { Soft, Balanced, Vivid }

internal data class Appearance(
    val mode: ThemeMode = ThemeMode.Auto,
    val palette: ThemePalette = ThemePalette.Workspace,
    val tone: ThemeTone = ThemeTone.Balanced,
    val terminalFont: String = "",
    val interfaceFont: String = "",
) {
    fun encode() = JSONObject().put("mode", mode.name).put("palette", palette.name)
        .put("tone", tone.name).put("terminalFont", terminalFont).put("interfaceFont", interfaceFont)

    companion object {
        fun decode(json: JSONObject) = Appearance(
            ThemeMode.entries.firstOrNull { it.name == json.optString("mode") } ?: ThemeMode.Auto,
            ThemePalette.entries.firstOrNull { it.name == json.optString("palette") } ?: ThemePalette.Workspace,
            ThemeTone.entries.firstOrNull { it.name == json.optString("tone") } ?: ThemeTone.Balanced,
            json.optString("terminalFont"), json.optString("interfaceFont"),
        )
    }
}
