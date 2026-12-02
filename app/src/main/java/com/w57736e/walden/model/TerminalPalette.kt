package com.w57736e.walden.model

import org.json.JSONArray
import org.json.JSONObject

internal enum class TerminalColorMode { Classic, Monet, Custom }

internal data class TerminalScheme(val id: String, val name: String, val palette: TerminalPalette) {
    fun encode() = JSONObject().put("id", id).put("name", name).put("palette", palette.encode())
}

internal data class TerminalPalette(
    val foreground: Int,
    val background: Int,
    val cursor: Int,
    val ansi: List<Int>,
) {
    fun colors() = listOf(foreground, background, cursor) + ansi

    fun withColor(index: Int, color: Int): TerminalPalette = when (index) {
        0 -> copy(foreground = color)
        1 -> copy(background = color)
        2 -> copy(cursor = color)
        else -> copy(ansi = ansi.toMutableList().apply { set(index - 3, color) })
    }

    fun encode() = JSONObject().put("foreground", foreground).put("background", background)
        .put("cursor", cursor).put("ansi", JSONArray(ansi))

    companion object {
        val Classic = TerminalPalette(0xffdce0ec.toInt(), 0xff242a3a.toInt(), 0xffdce0ec.toInt(),
            listOf(0x000000, 0xe00000, 0x00e000, 0xe0e000, 0x0000e0, 0xe000e0, 0x00e0e0, 0xe0e0e0,
                0x808080, 0xff4040, 0x40ff40, 0xffff40, 0x4040ff, 0xff40ff, 0x40ffff, 0xffffff)
                .map { it or 0xff000000.toInt() })

        fun parseHex(text: String): Int? = text.trim().removePrefix("#")
            .takeIf { it.length == 6 && it.all { digit -> digit in '0'..'9' || digit.lowercaseChar() in 'a'..'f' } }
            ?.toIntOrNull(16)?.or(0xff000000.toInt())

        fun decode(json: JSONObject?): TerminalPalette {
            if (json == null) return Classic
            fun opaque(color: Int) = color or 0xff000000.toInt()
            val ansi = json.optJSONArray("ansi")
            return TerminalPalette(
                opaque(json.optInt("foreground", Classic.foreground)),
                opaque(json.optInt("background", Classic.background)),
                opaque(json.optInt("cursor", Classic.cursor)),
                Classic.ansi.mapIndexed { index, fallback -> opaque(ansi?.optInt(index, fallback) ?: fallback) },
            )
        }
    }
}
