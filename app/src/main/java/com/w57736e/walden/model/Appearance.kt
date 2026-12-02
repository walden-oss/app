package com.w57736e.walden.model

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal enum class ThemeMode { Auto, Light, Dark }
internal enum class ThemePalette { Workspace, Wallpaper, Indigo, Teal, Ochre, Rose }
internal enum class ThemeTone { TonalSpot, Neutral, Vibrant, Expressive, Fidelity, Content, Monochrome, Rainbow, FruitSalad }
internal enum class TerminalRenderer { Canvas, Gles }
internal enum class ThemeColorSpec { Material2021, Material2025 }

internal data class Appearance(
    val mode: ThemeMode = ThemeMode.Auto,
    val palette: ThemePalette = ThemePalette.Workspace,
    val tone: ThemeTone = ThemeTone.TonalSpot,
    val terminalFonts: List<String> = emptyList(),
    val interfaceFont: String = "",
    val colorSpec: ThemeColorSpec = ThemeColorSpec.Material2025,
    val terminalColors: TerminalColorMode = TerminalColorMode.Classic,
    val terminalSchemes: List<TerminalScheme> = emptyList(),
    val activeTerminalScheme: String = "",
    val terminalFontSizeSp: Int = 0,
    val terminalRenderer: TerminalRenderer = TerminalRenderer.Canvas,
    val terminalAvoidCutout: Boolean = false,
    val homeTerminalHeightPercent: Int = DefaultTerminalHeightPercent,
    val rememberTerminalZoom: Boolean = false,
    val terminalShortcuts: TerminalShortcutPreferences = TerminalShortcutPreferences(),
    val desktopOverlays: DesktopOverlayAppearance = DesktopOverlayAppearance(),
) {
    fun withTerminalFont(id: String): Appearance =
        if (id in terminalFonts || terminalFonts.size >= MaxTerminalFonts) this
        else copy(terminalFonts = terminalFonts + id)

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
        .put("colorSpec", colorSpec.name).put("tone", tone.name).put("terminalFonts", JSONArray(terminalFonts))
        .put("interfaceFont", interfaceFont)
        .put("terminalRenderer", terminalRenderer.name).put("terminalFontSizeSp", terminalFontSizeSp).put("terminalAvoidCutout", terminalAvoidCutout)
        .put("homeTerminalHeightPercent", homeTerminalHeightPercent)
        .put("rememberTerminalZoom", rememberTerminalZoom)
        .put("terminalShortcuts", terminalShortcuts.encode())
        .put("desktopOverlays", desktopOverlays.encode())

    companion object {
        const val DefaultTerminalHeightPercent = 45
        const val MaxTerminalFonts = 16
        const val TerminalHeightStep = 5
        val TerminalHeightPercent = 10..100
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
            val chain = json.optJSONArray("terminalFonts")?.let { fonts ->
                (0 until fonts.length()).asSequence().map(fonts::optString).filter(String::isNotBlank)
                    .distinct().take(MaxTerminalFonts).toList()
            } ?: listOfNotNull(json.optString("terminalFont").takeIf(String::isNotBlank))
            val id = json.optString("activeTerminalScheme", schemes.firstOrNull()?.id.orEmpty())
            val terminalMode = TerminalColorMode.entries.firstOrNull { it.name == json.optString("terminalColors") }
                ?: TerminalColorMode.Classic
            val previousRows = json.optInt("homeTerminalRows", 18).coerceIn(6, 40)
            val previousHeight = (previousRows * 100f / (40 * TerminalHeightStep)).roundToInt() * TerminalHeightStep
            return Appearance(
                mode = ThemeMode.entries.firstOrNull { it.name == json.optString("mode") } ?: ThemeMode.Auto,
                palette = ThemePalette.entries.firstOrNull { it.name == json.optString("palette") } ?: ThemePalette.Workspace,
                tone = when (val tone = json.optString("tone")) {
                    "Soft" -> ThemeTone.Neutral
                    "Vivid" -> ThemeTone.Vibrant
                    else -> ThemeTone.entries.firstOrNull { it.name == tone } ?: ThemeTone.TonalSpot
                },
                terminalFonts = chain,
                interfaceFont = json.optString("interfaceFont"),
                colorSpec = ThemeColorSpec.entries.firstOrNull { it.name == json.optString("colorSpec") }
                    ?: ThemeColorSpec.Material2025,
                terminalColors = if (terminalMode == TerminalColorMode.Custom && schemes.none { it.id == id })
                    TerminalColorMode.Monet else terminalMode,
                terminalSchemes = schemes,
                activeTerminalScheme = id,
                terminalRenderer = TerminalRenderer.entries.firstOrNull { it.name == json.optString("terminalRenderer") }
                    ?: TerminalRenderer.Canvas,
                terminalAvoidCutout = json.optBoolean("terminalAvoidCutout"),
                terminalFontSizeSp = json.optInt("terminalFontSizeSp").takeIf { it in TerminalTextSizes } ?: 0,
                homeTerminalHeightPercent = json.optInt("homeTerminalHeightPercent", previousHeight).coerceIn(TerminalHeightPercent),
                rememberTerminalZoom = json.optBoolean("rememberTerminalZoom"),
                terminalShortcuts = TerminalShortcutPreferences.decode(json.optJSONObject("terminalShortcuts")),
                desktopOverlays = DesktopOverlayAppearance.decode(json.optJSONObject("desktopOverlays")),
            )
        }
    }
}
