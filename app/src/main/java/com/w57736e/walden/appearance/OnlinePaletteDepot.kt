package com.w57736e.walden.appearance

import com.w57736e.walden.R
import com.w57736e.walden.model.TerminalPalette
import com.w57736e.walden.tr
import java.net.URI

internal data class OnlinePalette(val file: String, val name: String)

internal class OnlinePaletteDepot {
    @Volatile private var cached: List<OnlinePalette>? = null

    fun catalog(refresh: Boolean): List<OnlinePalette> {
        cached?.takeUnless { refresh }?.let { return it }
        val root = tree("master")
        val directory = (0 until root.length()).asSequence().map(root::getJSONObject)
            .firstOrNull { it.optString("path") == "windowsterminal" && it.optString("type") == "tree" }
            ?.getString("sha") ?: error(tr(R.string.appearance_catalog_invalid))
        require(directory.matches(Regex("[0-9a-f]{40}")))
        val entries = tree(directory)
        return (0 until entries.length()).mapNotNull { index ->
            val node = entries.getJSONObject(index)
            val file = node.optString("path")
            if (node.optString("type") != "blob" || !file.endsWith(".json") || '/' in file ||
                file.any(Char::isISOControl)) null
            else OnlinePalette(file, file.removeSuffix(".json"))
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }).also {
            require(it.isNotEmpty()) { tr(R.string.appearance_catalog_invalid) }
            cached = it
        }
    }

    fun load(entry: OnlinePalette): TerminalPalette {
        val path = URI(null, null, "/master/windowsterminal/${entry.file}", null).toASCIIString()
        val json = AppearanceHttp.json("https://raw.githubusercontent.com/mbadolato/iTerm2-Color-Schemes$path", 16384)
        fun color(key: String) = TerminalPalette.parseHex(json.optString(key))
            ?: error(tr(R.string.appearance_catalog_invalid))
        val foreground = color("foreground")
        val cursor = TerminalPalette.parseHex(json.optString("cursorColor")) ?: foreground
        return TerminalPalette(foreground, color("background"), cursor, ansiKeys.map(::color))
    }

    private fun tree(ref: String) = AppearanceHttp.json("$repository/git/trees/$ref").let {
        require(!it.optBoolean("truncated")) { tr(R.string.appearance_catalog_invalid) }
        it.getJSONArray("tree")
    }

    private companion object {
        const val repository = "https://api.github.com/repos/mbadolato/iTerm2-Color-Schemes"
        val ansiKeys = listOf("black", "red", "green", "yellow", "blue", "purple", "cyan", "white",
            "brightBlack", "brightRed", "brightGreen", "brightYellow", "brightBlue", "brightPurple", "brightCyan", "brightWhite")
    }
}
