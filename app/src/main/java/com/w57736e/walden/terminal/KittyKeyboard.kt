package com.w57736e.walden.terminal

import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.KeyEvent.*

internal object KittyKeyboard {
    private const val DISAMBIGUATE = 1
    private const val EVENTS = 2
    private const val ALTERNATES = 4
    private const val ALL_KEYS = 8
    private const val TEXT = 16
    private val noEvent = ByteArray(0)
    private val baseLayout by lazy { KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD) }

    private data class Functional(val code: Int, val end: Char = 'u', val legacyText: Boolean = false)

    private val functions = mapOf(
        KEYCODE_ESCAPE to Functional(27),
        KEYCODE_ENTER to Functional(13, legacyText = true),
        KEYCODE_TAB to Functional(9, legacyText = true),
        KEYCODE_DEL to Functional(127, legacyText = true),
        KEYCODE_DPAD_UP to Functional(1, 'A'), KEYCODE_DPAD_DOWN to Functional(1, 'B'),
        KEYCODE_DPAD_RIGHT to Functional(1, 'C'), KEYCODE_DPAD_LEFT to Functional(1, 'D'),
        KEYCODE_MOVE_END to Functional(1, 'F'), KEYCODE_MOVE_HOME to Functional(1, 'H'),
        KEYCODE_INSERT to Functional(2, '~'), KEYCODE_FORWARD_DEL to Functional(3, '~'),
        KEYCODE_PAGE_UP to Functional(5, '~'), KEYCODE_PAGE_DOWN to Functional(6, '~'),
        KEYCODE_F1 to Functional(1, 'P'), KEYCODE_F2 to Functional(1, 'Q'),
        KEYCODE_F3 to Functional(13, '~'), KEYCODE_F4 to Functional(1, 'S'),
        KEYCODE_F5 to Functional(15, '~'), KEYCODE_F6 to Functional(17, '~'),
        KEYCODE_F7 to Functional(18, '~'), KEYCODE_F8 to Functional(19, '~'),
        KEYCODE_F9 to Functional(20, '~'), KEYCODE_F10 to Functional(21, '~'),
        KEYCODE_F11 to Functional(23, '~'), KEYCODE_F12 to Functional(24, '~'),
        KEYCODE_CAPS_LOCK to Functional(57358), KEYCODE_SCROLL_LOCK to Functional(57359),
        KEYCODE_NUM_LOCK to Functional(57360), KEYCODE_SYSRQ to Functional(57361),
        KEYCODE_BREAK to Functional(57362), KEYCODE_MENU to Functional(57363),
        KEYCODE_NUMPAD_DOT to Functional(57409), KEYCODE_NUMPAD_DIVIDE to Functional(57410),
        KEYCODE_NUMPAD_MULTIPLY to Functional(57411), KEYCODE_NUMPAD_SUBTRACT to Functional(57412),
        KEYCODE_NUMPAD_ADD to Functional(57413), KEYCODE_NUMPAD_ENTER to Functional(57414),
        KEYCODE_NUMPAD_EQUALS to Functional(57415), KEYCODE_NUMPAD_COMMA to Functional(57416),
    )
    private val modifierKeys = mapOf(
        KEYCODE_SHIFT_LEFT to 57441, KEYCODE_CTRL_LEFT to 57442,
        KEYCODE_ALT_LEFT to 57443, KEYCODE_META_LEFT to 57444,
        KEYCODE_SHIFT_RIGHT to 57447, KEYCODE_CTRL_RIGHT to 57448,
        KEYCODE_ALT_RIGHT to 57449, KEYCODE_META_RIGHT to 57450,
    )

    fun hasPriority(event: KeyEvent, flags: Int): Boolean =
        flags and ALL_KEYS != 0 ||
            flags and DISAMBIGUATE != 0 && (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed)

    /** Null requests the VT-compatible libvterm encoder. An empty array consumes a silent event. */
    fun encode(event: KeyEvent, flags: Int): ByteArray? {
        if (flags == 0 || event.action !in ACTION_DOWN..ACTION_UP) return null
        val allKeys = flags and ALL_KEYS != 0
        val disambiguate = allKeys || flags and DISAMBIGUATE != 0
        val events = flags and EVENTS != 0
        val key = event.keyCode
        val modifierCode = modifierKeys[key]
        if (modifierCode != null && !allKeys) return null

        val meta = normalizeMetaState(event.metaState)
        val shift = meta and META_SHIFT_ON != 0
        val alt = meta and META_ALT_ON != 0
        val ctrl = meta and META_CTRL_ON != 0
        val superKey = meta and META_META_ON != 0
        val mods = (if (shift) 1 else 0) or (if (alt) 2 else 0) or (if (ctrl) 4 else 0) or
            (if (superKey) 8 else 0)
        val functional = when {
            modifierCode != null -> Functional(modifierCode)
            key in KEYCODE_NUMPAD_0..KEYCODE_NUMPAD_9 -> Functional(57399 + key - KEYCODE_NUMPAD_0)
            else -> functions[key]
        }
        val nativeText = event.unicodeChar.printable()
        val base = functional?.code ?: event.getUnicodeChar(0).printable()
        if (base == 0) return null
        val keypad = key in KEYCODE_NUMPAD_0..KEYCODE_NUMPAD_EQUALS
        val shortcut = alt || ctrl || superKey
        val moved = functional?.end != null && functional.end != 'u'
        val legacyText = functional?.legacyText == true || keypad && nativeText != 0
        val encode = allKeys || moved && (disambiguate || events) ||
            disambiguate && !legacyText && (functional != null || shortcut) ||
            events && functional != null && !legacyText
        if (!encode) return null
        if (event.action == ACTION_UP && !events) return noEvent

        val type = when {
            !events -> 1
            event.action == ACTION_UP -> 3
            event.repeatCount > 0 -> 2
            else -> 1
        }
        val locks = (if (meta and META_CAPS_LOCK_ON != 0) 64 else 0) or
            (if (meta and META_NUM_LOCK_ON != 0) 128 else 0)
        val modifiers = 1 + mods + if (allKeys || nativeText == 0) locks else 0
        val alternate = if (flags and ALTERNATES != 0 && functional == null) {
            val shifted = if (shift) event.getUnicodeChar(META_SHIFT_ON).printable().takeIf { it != base } ?: 0 else 0
            val physical = baseLayout.get(key, 0).printable().takeIf { it != base } ?: 0
            when {
                physical != 0 -> ":${if (shifted == 0) "" else shifted}:$physical"
                shifted != 0 -> ":$shifted"
                else -> ""
            }
        } else ""
        val associatedText = if (allKeys && flags and TEXT != 0 && event.action == ACTION_DOWN &&
            !ctrl && !superKey) nativeText else 0
        val end = functional?.end ?: 'u'
        return buildString {
            append("\u001b[")
            if (end == '~' || base != 1 || modifiers != 1 || type != 1 || associatedText != 0)
                append(base)
            append(alternate)
            if (modifiers != 1 || type != 1 || associatedText != 0) {
                append(';').append(modifiers)
                if (type != 1) append(':').append(type)
            }
            if (associatedText != 0) append(';').append(associatedText)
            append(end)
        }.encodeToByteArray()
    }

    fun commitText(text: CharSequence, flags: Int): ByteArray {
        if (flags and ALL_KEYS == 0) return text.toString().encodeToByteArray()
        if (flags and TEXT == 0) return noEvent
        val codepoints = text.toString().codePoints().toArray().filter { it.printable() != 0 }
        if (codepoints.isEmpty()) return noEvent
        return codepoints.chunked(32).joinToString("") { "\u001b[0;1;${it.joinToString(":")}u" }.encodeToByteArray()
    }

    private fun Int.printable(): Int = if (this in 32..Character.MAX_CODE_POINT &&
        !Character.isISOControl(this) && this !in 0xD800..0xDFFF) this else 0
}
