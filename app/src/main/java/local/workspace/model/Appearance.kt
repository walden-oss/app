package local.workspace.model

import org.json.JSONArray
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
    val terminalSchemes: List<TerminalScheme> = emptyList(),
    val activeTerminalScheme: String = "",
    val terminalFontSizeSp: Int = 0,
    val homeTerminalRows: Int = DefaultTerminalRows,
) {
    fun selectedScheme() = terminalSchemes.firstOrNull { it.id == activeTerminalScheme }

    fun saveScheme(scheme: TerminalScheme) = copy(terminalColors = TerminalColorMode.Custom, activeTerminalScheme = scheme.id,
        terminalSchemes = if (terminalSchemes.any { it.id == scheme.id })
            terminalSchemes.map { if (it.id == scheme.id) scheme else it } else terminalSchemes + scheme)

    fun deleteScheme(id: String): Appearance {
        val remaining = terminalSchemes.filterNot { it.id == id }
        if (id != activeTerminalScheme) return copy(terminalSchemes = remaining)
        return copy(terminalSchemes = remaining, terminalColors = TerminalColorMode.Monet, activeTerminalScheme = "")
    }

    fun encode() = JSONObject().put("mode", mode.name).put("palette", palette.name)
        .put("terminalColors", terminalColors.name).put("activeTerminalScheme", activeTerminalScheme)
        .put("terminalSchemes", JSONArray(terminalSchemes.map(TerminalScheme::encode)))
        .put("colorSpec", colorSpec.name).put("tone", tone.name).put("terminalFont", terminalFont).put("interfaceFont", interfaceFont)
        .put("terminalFontSizeSp", terminalFontSizeSp).put("homeTerminalRows", homeTerminalRows)

    companion object {
        const val DefaultTerminalRows = 18
        val TerminalRows = 6..40
        val TerminalTextSizes = 10..24

        fun decode(json: JSONObject): Appearance {
            val previous = json.optJSONObject("customTerminalPalette")
            val entries = json.optJSONArray("terminalSchemes")
            val schemes = if (entries == null && previous != null) {
                listOf(TerminalScheme("legacy", "", TerminalPalette.decode(previous)))
            } else buildList<TerminalScheme> {
                for (index in 0 until (entries?.length() ?: 0)) {
                    val entry = entries?.optJSONObject(index) ?: continue
                    val id = entry.optString("id")
                    val palette = entry.optJSONObject("palette") ?: continue
                    if (id.isNotBlank() && none { it.id == id })
                        add(TerminalScheme(id, entry.optString("name"), TerminalPalette.decode(palette)))
                }
            }
            val id = json.optString("activeTerminalScheme", schemes.firstOrNull()?.id.orEmpty())
            val terminalMode = TerminalColorMode.entries.firstOrNull { it.name == json.optString("terminalColors") }
                ?: TerminalColorMode.Classic
            return Appearance(
                mode = ThemeMode.entries.firstOrNull { it.name == json.optString("mode") } ?: ThemeMode.Auto,
                palette = ThemePalette.entries.firstOrNull { it.name == json.optString("palette") } ?: ThemePalette.Workspace,
                tone = when (val tone = json.optString("tone")) {
                    "Soft" -> ThemeTone.Neutral
                    "Vivid" -> ThemeTone.Vibrant
                    else -> ThemeTone.entries.firstOrNull { it.name == tone } ?: ThemeTone.TonalSpot
                },
                terminalFont = json.optString("terminalFont"),
                interfaceFont = json.optString("interfaceFont"),
                colorSpec = ThemeColorSpec.entries.firstOrNull { it.name == json.optString("colorSpec") }
                    ?: ThemeColorSpec.Material2025,
                terminalColors = if (terminalMode == TerminalColorMode.Custom && schemes.none { it.id == id })
                    TerminalColorMode.Monet else terminalMode,
                terminalSchemes = schemes,
                activeTerminalScheme = id,
                terminalFontSizeSp = json.optInt("terminalFontSizeSp").takeIf { it in TerminalTextSizes } ?: 0,
                homeTerminalRows = json.optInt("homeTerminalRows", DefaultTerminalRows).coerceIn(TerminalRows),
            )
        }
    }
}
