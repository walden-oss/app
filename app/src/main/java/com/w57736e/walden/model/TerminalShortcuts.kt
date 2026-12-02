package com.w57736e.walden.model

import android.view.KeyEvent
import com.w57736e.walden.R
import com.w57736e.walden.tr
import org.json.JSONArray
import org.json.JSONObject

internal enum class ShortcutDensity(private val title: Int) {
    Compact(R.string.shortcuts_compact), Standard(R.string.shortcuts_standard);

    val label get() = tr(title)
}

internal enum class TerminalModifier(val mask: Int, val label: String) {
    Ctrl(KeyEvent.META_CTRL_ON, "Ctrl"), Alt(KeyEvent.META_ALT_ON, "Alt"),
    Shift(KeyEvent.META_SHIFT_ON, "Shift"), Super(KeyEvent.META_META_ON, "Super");
}

internal data class TerminalChord(val key: Int? = null, val modifiers: Int = 0) {
    val assigned get() = key != null || modifiers != 0
    val label get() = (TerminalModifier.entries.filter { modifiers and it.mask != 0 }.map { it.label } +
        listOfNotNull(key?.let(TerminalKeyCatalog::label))).joinToString(" + ")

    fun encode() = JSONObject().put("key", key ?: 0).put("modifiers", modifiers)

    companion object {
        private val validModifiers = TerminalModifier.entries.fold(0) { bits, modifier -> bits or modifier.mask }

        fun decode(json: JSONObject?) = json?.let {
            TerminalChord(it.optInt("key").takeIf(TerminalKeyCatalog::contains), it.optInt("modifiers") and validModifiers)
                .takeIf(TerminalChord::assigned)
        }
    }
}

internal object TerminalKeyCatalog {
    val editing = linkedMapOf(
        KeyEvent.KEYCODE_ESCAPE to "Esc", KeyEvent.KEYCODE_TAB to "Tab", KeyEvent.KEYCODE_ENTER to "Enter",
        KeyEvent.KEYCODE_DEL to "Backspace", KeyEvent.KEYCODE_FORWARD_DEL to "Del", KeyEvent.KEYCODE_INSERT to "Ins",
        KeyEvent.KEYCODE_MOVE_HOME to "Home", KeyEvent.KEYCODE_MOVE_END to "End",
        KeyEvent.KEYCODE_PAGE_UP to "PgUp", KeyEvent.KEYCODE_PAGE_DOWN to "PgDn",
        KeyEvent.KEYCODE_DPAD_LEFT to "←", KeyEvent.KEYCODE_DPAD_UP to "↑",
        KeyEvent.KEYCODE_DPAD_DOWN to "↓", KeyEvent.KEYCODE_DPAD_RIGHT to "→", KeyEvent.KEYCODE_SPACE to "Space",
    )
    val letters = ('A'..'Z').associate { KeyEvent.KEYCODE_A + (it - 'A') to it.toString() }
    val numbers = ('0'..'9').associate { KeyEvent.KEYCODE_0 + (it - '0') to it.toString() }
    val symbols = linkedMapOf(
        KeyEvent.KEYCODE_GRAVE to "`", KeyEvent.KEYCODE_MINUS to "-", KeyEvent.KEYCODE_EQUALS to "=",
        KeyEvent.KEYCODE_LEFT_BRACKET to "[", KeyEvent.KEYCODE_RIGHT_BRACKET to "]", KeyEvent.KEYCODE_BACKSLASH to "\\",
        KeyEvent.KEYCODE_SEMICOLON to ";", KeyEvent.KEYCODE_APOSTROPHE to "'", KeyEvent.KEYCODE_COMMA to ",",
        KeyEvent.KEYCODE_PERIOD to ".", KeyEvent.KEYCODE_SLASH to "/",
    )
    val functions = (1..12).associate { KeyEvent.KEYCODE_F1 + it - 1 to "F$it" }
    private val names = editing + letters + numbers + symbols + functions

    fun contains(code: Int) = code in names
    fun label(code: Int): String = when (code) {
        KeyEvent.KEYCODE_ENTER -> tr(R.string.key_enter)
        KeyEvent.KEYCODE_SPACE -> tr(R.string.terminal_key_space)
        else -> names.getValue(code)
    }
}

internal data class TerminalShortcut(
    val id: String,
    val name: String,
    val tap: TerminalChord,
    val hold: TerminalChord? = null,
    val startRow: Boolean = false,
) {
    val description: String get() {
        val resource = if (name == tap.label || name == terminalDefaults.firstOrNull { it.id == id }?.name)
            defaultLabels[id] else null
        return resource?.let { tr(it) } ?: name
    }

    fun encode(): JSONObject = JSONObject().put("id", id).put("name", name)
        .put("tap", tap.encode()).put("hold", hold?.encode()).put("startRow", startRow)

    companion object {
        const val MaxName = 24
        private val defaultLabels = mapOf(
            "left" to R.string.key_left, "up" to R.string.key_up, "down" to R.string.key_down,
            "right" to R.string.key_right, "enter" to R.string.key_enter, "interrupt" to R.string.key_interrupt,
        )

        fun decode(json: JSONObject): TerminalShortcut? {
            val id = json.optString("id").takeIf { it.matches(Regex("[A-Za-z0-9-]{1,64}")) } ?: return null
            val name = json.optString("name").filterNot(Char::isISOControl).trim().take(MaxName)
            val tap = TerminalChord.decode(json.optJSONObject("tap")) ?: return null
            return TerminalShortcut(id, name.ifEmpty { tap.label }, tap, TerminalChord.decode(json.optJSONObject("hold")),
                json.optBoolean("startRow"))
        }
    }
}

private val terminalDefaults = listOf(
    TerminalShortcut("escape", "Esc", TerminalChord(KeyEvent.KEYCODE_ESCAPE)),
    TerminalShortcut("tab", "Tab", TerminalChord(KeyEvent.KEYCODE_TAB)),
    TerminalShortcut("ctrl", "Ctrl", TerminalChord(modifiers = KeyEvent.META_CTRL_ON)),
    TerminalShortcut("alt", "Alt", TerminalChord(modifiers = KeyEvent.META_ALT_ON)),
    TerminalShortcut("left", "←", TerminalChord(KeyEvent.KEYCODE_DPAD_LEFT), TerminalChord(KeyEvent.KEYCODE_MOVE_HOME)),
    TerminalShortcut("up", "↑", TerminalChord(KeyEvent.KEYCODE_DPAD_UP), TerminalChord(KeyEvent.KEYCODE_PAGE_UP)),
    TerminalShortcut("down", "↓", TerminalChord(KeyEvent.KEYCODE_DPAD_DOWN), TerminalChord(KeyEvent.KEYCODE_PAGE_DOWN)),
    TerminalShortcut("right", "→", TerminalChord(KeyEvent.KEYCODE_DPAD_RIGHT), TerminalChord(KeyEvent.KEYCODE_MOVE_END)),
    TerminalShortcut("enter", "↵", TerminalChord(KeyEvent.KEYCODE_ENTER)),
    TerminalShortcut("interrupt", "^C", TerminalChord(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON)),
    TerminalShortcut("home", "Home", TerminalChord(KeyEvent.KEYCODE_MOVE_HOME)),
    TerminalShortcut("end", "End", TerminalChord(KeyEvent.KEYCODE_MOVE_END)),
    TerminalShortcut("page-up", "PgUp", TerminalChord(KeyEvent.KEYCODE_PAGE_UP)),
    TerminalShortcut("page-down", "PgDn", TerminalChord(KeyEvent.KEYCODE_PAGE_DOWN)),
)

internal data class TerminalShortcutPreferences(
    val enabled: Boolean = true,
    val hideWithHardware: Boolean = true,
    val density: ShortcutDensity = ShortcutDensity.Compact,
    val wrap: Boolean = false,
    val keys: List<TerminalShortcut> = terminalDefaults,
) {
    fun visible(keyboardConnected: Boolean) = enabled && !(hideWithHardware && keyboardConnected)

    fun encode(): JSONObject = JSONObject().put("enabled", enabled).put("hideWithHardware", hideWithHardware)
        .put("density", density.name).put("wrap", wrap).put("keys", JSONArray(keys.map(TerminalShortcut::encode)))

    companion object {
        fun decode(json: JSONObject?, defaults: TerminalShortcutPreferences = TerminalShortcutPreferences()): TerminalShortcutPreferences {
            if (json == null) return defaults
            val keys = json.optJSONArray("keys")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    array.optJSONObject(index)?.let(TerminalShortcut::decode)
                }.distinctBy(TerminalShortcut::id)
            } ?: defaults.keys
            return TerminalShortcutPreferences(
                enabled = json.optBoolean("enabled", defaults.enabled && json.optString("mode") != "Hidden"),
                hideWithHardware = json.optBoolean("hideWithHardware", defaults.hideWithHardware),
                density = ShortcutDensity.entries.firstOrNull { it.name == json.optString("density") } ?: defaults.density,
                wrap = json.optBoolean("wrap", defaults.wrap),
                keys = keys,
            )
        }
    }
}
