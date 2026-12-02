package com.w57736e.walden.input

import com.w57736e.walden.R
import com.w57736e.walden.tr

import android.view.KeyEvent
import android.view.InputDevice
import androidx.compose.runtime.staticCompositionLocalOf
import com.w57736e.walden.model.Settings

internal fun isDirectionalKey(keyCode: Int) = keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT

internal enum class KeyNamespace { Evdev, Android }

internal data class SourceKey(val namespace: KeyNamespace, val code: Int) {
    fun binding(settings: Settings): Int? = when (namespace) {
        KeyNamespace.Evdev -> settings.keyMap[code]
        KeyNamespace.Android -> settings.androidKeyMap[code]
    }

    fun bind(settings: Settings, target: Int?): Settings {
        fun replace(map: Map<Int, Int>) = if (target == null) map - code else map + (code to target)
        return when (namespace) {
            KeyNamespace.Evdev -> settings.copy(keyMap = replace(settings.keyMap))
            KeyNamespace.Android -> settings.copy(androidKeyMap = replace(settings.androidKeyMap))
        }
    }

    val label: String
        get() = keycap?.label ?: when (namespace) {
            KeyNamespace.Evdev -> tr(R.string.text_scan_code_1, code)
            KeyNamespace.Android -> KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").replace('_', ' ')
        }

    val keycap: Keycap?
        get() = when (namespace) {
            KeyNamespace.Evdev -> KeyboardLayout.byEvdev[code]
            KeyNamespace.Android -> KeyboardLayout.byAndroid[code]
        }
}

internal data class HardwareStroke(
    val source: SourceKey,
    val physicalCode: Int,
    val androidCode: Int,
    val deviceId: Int,
    val deviceName: String,
    val action: Int,
    val repeat: Int,
    val gamepad: Boolean = false,
) {
    val down get() = action == KeyEvent.ACTION_DOWN
    val id get() = Triple(deviceId, physicalCode, androidCode)
    val effectiveDefault: Int?
        get() = source.keycap?.code ?: physicalCode.takeIf { it in 1..767 }
    private val declaredBinding: SourceKey
        get() = SourceKey(KeyNamespace.Android, androidCode)

    fun target(settings: Settings): Int? {
        declaredBinding.binding(settings)?.let { return it }
        val scan = physicalCode.takeIf { it in 1..767 } ?: effectiveDefault
        if (scan != null) {
            SourceKey(KeyNamespace.Evdev, scan).binding(settings)?.let { return it }
        }
        val fallback = if (settings.desktop.preferScanCodes) effectiveDefault
            else KeyboardLayout.byAndroid[androidCode]?.code ?: effectiveDefault
        return fallback.takeUnless { KeyboardLayout.byAndroid[androidCode]?.system == true }
    }

    companion object {
        fun from(event: KeyEvent): HardwareStroke? {
            if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return null
            if (event.keyCode in reservedAndroid || (event.scanCode !in 1..767 && event.keyCode <= 0)) return null
            val physical = event.scanCode
            val cap = KeyboardLayout.byAndroid[event.keyCode]
            val source = when {
                cap?.system == true -> SourceKey(KeyNamespace.Android, event.keyCode)
                physical in 1..767 -> SourceKey(KeyNamespace.Evdev, physical)
                cap != null -> SourceKey(KeyNamespace.Evdev, cap.code)
                else -> SourceKey(KeyNamespace.Android, event.keyCode)
            }
            return HardwareStroke(source, physical, event.keyCode, event.deviceId,
                event.device?.takeUnless { it.isVirtual }?.name.orEmpty(), event.action, event.repeatCount,
                event.isFromSource(InputDevice.SOURCE_GAMEPAD) || event.isFromSource(InputDevice.SOURCE_JOYSTICK))
        }

        private val reservedAndroid = setOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_SLEEP, KeyEvent.KEYCODE_WAKEUP, KeyEvent.KEYCODE_APP_SWITCH)
    }
}

/** Handles keys before they reach focused Compose controls or Android volume handling. */
internal class HardwareInputRouter {
    private data class Listener(val throughAccessibility: Boolean, val handler: (HardwareStroke) -> Boolean,
                                val accessibilityEnabled: () -> Boolean)
    private var listener: Listener? = null
    private val claimed = mutableSetOf<Triple<Int, Int, Int>>()

    fun listen(throughAccessibility: Boolean = false, accessibilityEnabled: () -> Boolean = { true },
               handler: (HardwareStroke) -> Boolean): AutoCloseable {
        val registered = Listener(throughAccessibility, handler, accessibilityEnabled)
        listener = registered
        return AutoCloseable { if (listener === registered) listener = null }
    }

    fun dispatch(event: KeyEvent, fromAccessibility: Boolean = false): Boolean {
        val current = listener?.takeIf { !fromAccessibility || it.throughAccessibility && it.accessibilityEnabled() }
        if (fromAccessibility && current == null) return false
        val stroke = HardwareStroke.from(event) ?: return false
        val id = stroke.id
        if (!stroke.down && claimed.remove(id)) {
            current?.handler?.invoke(stroke)
            return true
        }
        if (stroke.down && stroke.repeat > 0 && id in claimed) return true
        if (current?.handler?.invoke(stroke) == true) {
            if (stroke.down) claimed += id
            return true
        }
        return false
    }

    fun clearPressed() = claimed.clear()
}

internal val LocalHardwareInputRouter = staticCompositionLocalOf<HardwareInputRouter> {
    error("Hardware input router is unavailable")
}

internal class DesktopKeys(private val settings: Settings, private val emit: (Int, Int) -> Unit) {
    private val routing = mutableMapOf<Triple<Int, Int, Int>, Int>()

    fun handle(stroke: HardwareStroke): Boolean {
        if (settings.desktop.ignoreGamepad && stroke.gamepad) return true
        if (stroke.down) {
            val output = stroke.target(settings) ?: return false
            if (stroke.repeat == 0 && stroke.id !in routing) {
                if (output != 0 && output !in routing.values) emit(KeyEvent.ACTION_DOWN, output)
                routing[stroke.id] = output
            }
        } else {
            val output = routing.remove(stroke.id) ?: return false
            if (output != 0 && output !in routing.values) emit(KeyEvent.ACTION_UP, output)
        }
        return true
    }

    fun clear() = routing.clear()
}

internal data class Keycap(
    val code: Int,
    val rawLabel: String,
    val android: Int,
    val x: Float,
    val y: Float,
    val width: Float = 1f,
    val height: Float = 1f,
    val secondary: String = "",
    val system: Boolean = false,
    val labelResource: Int = 0,
) {
    val label get() = if (labelResource == 0) rawLabel else tr(labelResource)
    val source get() = if (system && android > 0) SourceKey(KeyNamespace.Android, android)
        else SourceKey(KeyNamespace.Evdev, code)
    val displayName get() = if (secondary.isNotEmpty()) "$label $secondary" else label
}

internal object KeyboardLayout {
    private class Builder {
        val keys = mutableListOf<Keycap>()

        fun key(code: Int, cap: String, android: String, x: Float, y: Float, width: Float = 1f,
            height: Float = 1f, hint: String = "", system: Boolean = false) {
            keys += Keycap(code, cap, KeyEvent.keyCodeFromString("KEYCODE_$android"),
                x, y, width, height, hint, system)
        }

        fun key(code: Int, label: Int, android: String, x: Float, y: Float, system: Boolean) {
            keys += Keycap(code, "", KeyEvent.keyCodeFromString("KEYCODE_$android"), x, y,
                system = system, labelResource = label)
        }

        fun row(y: Float, x: Float, code: Int, labels: String) =
            labels.forEachIndexed { index, char -> key(code + index, char.toString(), char.toString(), x + index, y) }
    }

    val keys: List<Keycap> = Builder().apply {
        key(1, "Esc", "ESCAPE", 0f, 0f)
        for (f in 1..12) key(when (f) { 11 -> 87; 12 -> 88; else -> 58 + f },
            "F$f", "F$f", f + 0.75f + (f - 1) / 4 * 0.5f, 0f)
        key(99, "PrtSc", "SYSRQ", 15.5f, 0f)
        key(70, "ScrLk", "SCROLL_LOCK", 16.5f, 0f)
        key(119, "Pause", "BREAK", 17.5f, 0f)

        key(41, "`", "GRAVE", 0f, 1.35f, hint = "~")
        for (digit in 1..10) {
            val cap = (digit % 10).toString()
            key(digit + 1, cap, cap, digit.toFloat(), 1.35f, hint = "!@#\$%^&*()"[digit - 1].toString())
        }
        key(12, "-", "MINUS", 11f, 1.35f, hint = "_")
        key(13, "=", "EQUALS", 12f, 1.35f, hint = "+")
        key(14, "Backspace", "DEL", 13f, 1.35f, 2f)
        key(15, "Tab", "TAB", 0f, 2.35f, 1.5f)
        row(2.35f, 1.5f, 16, "QWERTYUIOP")
        key(26, "[", "LEFT_BRACKET", 11.5f, 2.35f, hint = "{")
        key(27, "]", "RIGHT_BRACKET", 12.5f, 2.35f, hint = "}")
        key(43, "\\", "BACKSLASH", 13.5f, 2.35f, 1.5f, hint = "|")
        key(58, "Caps", "CAPS_LOCK", 0f, 3.35f, 1.75f)
        row(3.35f, 1.75f, 30, "ASDFGHJKL")
        key(39, ";", "SEMICOLON", 10.75f, 3.35f, hint = ":")
        key(40, "'", "APOSTROPHE", 11.75f, 3.35f, hint = "\"")
        key(28, "Enter", "ENTER", 12.75f, 3.35f, 2.25f)
        key(42, "Shift", "SHIFT_LEFT", 0f, 4.35f, 2.25f)
        row(4.35f, 2.25f, 44, "ZXCVBNM")
        key(51, ",", "COMMA", 9.25f, 4.35f, hint = "<")
        key(52, ".", "PERIOD", 10.25f, 4.35f, hint = ">")
        key(53, "/", "SLASH", 11.25f, 4.35f, hint = "?")
        key(54, "Shift", "SHIFT_RIGHT", 12.25f, 4.35f, 2.75f)
        key(29, "Ctrl", "CTRL_LEFT", 0f, 5.35f, 1.25f)
        key(125, "Super", "META_LEFT", 1.25f, 5.35f, 1.25f)
        key(56, "Alt", "ALT_LEFT", 2.5f, 5.35f, 1.25f)
        key(57, "Space", "SPACE", 3.75f, 5.35f, 6.25f)
        key(100, "Alt", "ALT_RIGHT", 10f, 5.35f, 1.25f)
        key(126, "Super", "META_RIGHT", 11.25f, 5.35f, 1.25f)
        key(127, "Menu", "MENU", 12.5f, 5.35f, 1.25f)
        key(97, "Ctrl", "CTRL_RIGHT", 13.75f, 5.35f, 1.25f)

        key(110, "Ins", "INSERT", 15.5f, 1.35f)
        key(102, "Home", "MOVE_HOME", 16.5f, 1.35f)
        key(104, "PgUp", "PAGE_UP", 17.5f, 1.35f)
        key(111, "Del", "FORWARD_DEL", 15.5f, 2.35f)
        key(107, "End", "MOVE_END", 16.5f, 2.35f)
        key(109, "PgDn", "PAGE_DOWN", 17.5f, 2.35f)
        key(103, "↑", "DPAD_UP", 16.5f, 4.35f)
        key(105, "←", "DPAD_LEFT", 15.5f, 5.35f)
        key(108, "↓", "DPAD_DOWN", 16.5f, 5.35f)
        key(106, "→", "DPAD_RIGHT", 17.5f, 5.35f)

        key(69, "Num", "NUM_LOCK", 19f, 1.35f)
        key(98, "/", "NUMPAD_DIVIDE", 20f, 1.35f)
        key(55, "*", "NUMPAD_MULTIPLY", 21f, 1.35f)
        key(74, "-", "NUMPAD_SUBTRACT", 22f, 1.35f)
        for (r in 0..2) for (c in 0..2) {
            val n = 7 - r * 3 + c
            val code = 71 + r * 4 + c
            key(code, n.toString(), "NUMPAD_$n", 19f + c, 2.35f + r)
        }
        key(78, "+", "NUMPAD_ADD", 22f, 2.35f, height = 2f)
        key(96, "Enter", "NUMPAD_ENTER", 22f, 4.35f, height = 2f)
        key(82, "0", "NUMPAD_0", 19f, 5.35f, width = 2f)
        key(83, ".", "NUMPAD_DOT", 21f, 5.35f)

        key(464, "Fn", "FUNCTION", 0f, 0f)
        key(113, R.string.text_mute, "VOLUME_MUTE", 0f, 0f, system = true)
        key(114, R.string.text_volume_down, "VOLUME_DOWN", 0f, 0f, system = true)
        key(115, R.string.text_volume_up, "VOLUME_UP", 0f, 0f, system = true)
        key(165, R.string.text_previous_track, "MEDIA_PREVIOUS", 0f, 0f, system = true)
        key(164, R.string.text_play_pause, "MEDIA_PLAY_PAUSE", 0f, 0f, system = true)
        key(163, R.string.text_next_track, "MEDIA_NEXT", 0f, 0f, system = true)
        key(224, R.string.text_brightness_down, "BRIGHTNESS_DOWN", 0f, 0f, system = true)
        key(225, R.string.text_brightness_up, "BRIGHTNESS_UP", 0f, 0f, system = true)
    }.keys

    val ansi = keys.take(104)
    val extras = keys.drop(104)
    val byEvdev = keys.associateBy { it.code }
    val byAndroid = keys.filter { it.android > 0 }.associateBy { it.android }

    fun label(code: Int): String = when (code) {
        0 -> tr(R.string.text_ignored)
        29 -> tr(R.string.text_left_ctrl)
        97 -> tr(R.string.text_right_ctrl)
        42 -> tr(R.string.text_left_shift)
        54 -> tr(R.string.text_right_shift)
        56 -> tr(R.string.text_left_alt)
        100 -> tr(R.string.text_right_alt)
        125 -> tr(R.string.text_left_super)
        126 -> tr(R.string.text_right_super)
        in 71..83, 55, 96, 98 -> byEvdev[code]?.let { tr(R.string.text_numpad_1, it.label) } ?: tr(R.string.text_key_1_336, code)
        else -> byEvdev[code]?.label ?: tr(R.string.text_key_1_336, code)
    }
}
