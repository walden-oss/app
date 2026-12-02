package com.w57736e.walden.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.model.TerminalChord
import com.w57736e.walden.model.TerminalKeyCatalog
import com.w57736e.walden.model.TerminalModifier
import com.w57736e.walden.model.TerminalShortcut
import com.w57736e.walden.model.TerminalShortcutPreferences
import com.w57736e.walden.model.ShortcutDensity
import com.w57736e.walden.terminal.TerminalTouchKeys
import com.w57736e.walden.tr
import java.util.UUID

@Composable
internal fun TerminalShortcutEditor(
    preferences: TerminalShortcutPreferences,
    defaults: TerminalShortcutPreferences = TerminalShortcutPreferences(),
    terminal: Boolean = true,
    save: (TerminalShortcutPreferences) -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val keys = preferences.keys
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsPanel(tr(R.string.shortcuts_layout)) {
            if (terminal) {
                ToggleRow(tr(R.string.terminal_shortcuts_visibility), "", preferences.enabled) {
                    save(preferences.copy(enabled = it))
                }
                ToggleRow(tr(R.string.shortcuts_hide_hardware), "", preferences.hideWithHardware) {
                    save(preferences.copy(hideWithHardware = it))
                }
            }
            ToggleRow(tr(R.string.shortcuts_wrap), "", preferences.wrap) {
                save(preferences.copy(wrap = it))
            }
            ChoiceGroup(ShortcutDensity.entries, preferences.density, { save(preferences.copy(density = it)) }) {
                Text(it.label, maxLines = 1)
            }
        }
        val palette = LocalTerminalPalette.current
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = Color(palette.background)) {
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (terminal) Text("~ $", Modifier.padding(start = 12.dp, top = 4.dp),
                    fontFamily = FontFamily.Monospace, color = Color(palette.foreground))
                TerminalTouchKeys(preferences, onKeyboard = null, onTap = { editing = it.id }, onHold = { editing = it.id },
                    modifier = Modifier.heightIn(max = 200.dp), selectedId = editing?.takeIf(String::isNotEmpty))
            }
        }
        SettingsPanel(tr(R.string.terminal_shortcuts_keys), action = {
            IconButton(onClick = { editing = "" }) {
                Icon(Icons.Filled.Add, tr(R.string.terminal_shortcut_add))
            }
        }) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                keys.forEachIndexed { index, shortcut ->
                    val shapes = MaterialTheme.shapes
                    val shape = when {
                        keys.size == 1 -> shapes.large
                        index == 0 -> RoundedCornerShape(18.dp, 18.dp, 5.dp, 5.dp)
                        index == keys.lastIndex -> RoundedCornerShape(5.dp, 5.dp, 18.dp, 18.dp)
                        else -> RoundedCornerShape(5.dp)
                    }
                    Surface(onClick = { editing = shortcut.id }, modifier = Modifier.fillMaxWidth(),
                        shape = shape, color = MaterialTheme.colorScheme.surfaceContainer) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Surface(shape = shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                                Text(shortcut.name, Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(shortcut.tap.label, style = MaterialTheme.typography.bodyMedium)
                                shortcut.hold?.let {
                                    Text(tr(R.string.terminal_shortcut_hold_action, it.label),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            if (keys != defaults.keys) TextButton(onClick = { save(preferences.copy(keys = defaults.keys)) }) {
                Text(tr(R.string.text_reset_to_default))
            }
        }
    }
    editing?.let { id ->
        val index = keys.indexOfFirst { it.id == id }
        val original = keys.getOrNull(index)
        val close = { editing = null }
        EditShortcutDialog(original, close,
            delete = original?.let { { save(preferences.copy(keys = keys.filterNot { key -> key.id == id })); close() } },
            up = if (index > 0) ({ save(preferences.copy(keys = keys.move(index, -1))) }) else null,
            down = if (index in 0 until keys.lastIndex) ({ save(preferences.copy(keys = keys.move(index, 1))) }) else null,
        ) { shortcut ->
            save(preferences.copy(keys = if (index < 0) keys + shortcut else keys.map { if (it.id == id) shortcut else it }))
            close()
        }
    }
}

private fun List<TerminalShortcut>.move(index: Int, step: Int) = toMutableList().apply {
    val item = removeAt(index)
    add(index + step, item)
}

private enum class ShortcutGesture { Tap, Hold }

@Composable
private fun EditShortcutDialog(original: TerminalShortcut?, close: () -> Unit, delete: (() -> Unit)?,
    up: (() -> Unit)?, down: (() -> Unit)?, save: (TerminalShortcut) -> Unit) {
    val id = remember(original?.id) { original?.id ?: UUID.randomUUID().toString() }
    var name by rememberSaveable(id) { mutableStateOf(original?.name.orEmpty()) }
    var tap by remember(id) { mutableStateOf(original?.tap) }
    var hold by remember(id) { mutableStateOf(original?.hold) }
    var startRow by rememberSaveable(id) { mutableStateOf(original?.startRow ?: false) }
    var gesture by rememberSaveable(id) { mutableStateOf<ShortcutGesture?>(null) }
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr(if (original == null) R.string.terminal_shortcut_add else R.string.terminal_shortcut_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TextField(name, { name = it.filterNot(Char::isISOControl).take(TerminalShortcut.MaxName) },
                    Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr(R.string.terminal_shortcut_name)) },
                    placeholder = tap?.let { { Text(it.label) } }, shape = MaterialTheme.shapes.large,
                    colors = TextFieldDefaults.colors(focusedContainerColor = colors.secondaryContainer,
                        unfocusedContainerColor = colors.surfaceContainerHighest, focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent))
                SettingAction(tr(R.string.terminal_shortcut_tap), tap?.label ?: tr(R.string.terminal_shortcut_choose)) {
                    gesture = ShortcutGesture.Tap
                }
                SettingAction(tr(R.string.terminal_shortcut_hold), hold?.label ?: tr(R.string.terminal_shortcut_none)) {
                    gesture = ShortcutGesture.Hold
                }
                ToggleRow(tr(R.string.shortcut_start_row), "", startRow) { startRow = it }
                if (original != null) Row {
                    IconButton(onClick = { up?.invoke() }, enabled = up != null) {
                        Icon(Icons.Filled.KeyboardArrowUp, tr(R.string.terminal_shortcut_move_up))
                    }
                    IconButton(onClick = { down?.invoke() }, enabled = down != null) {
                        Icon(Icons.Filled.KeyboardArrowDown, tr(R.string.terminal_shortcut_move_down))
                    }
                    IconButton(onClick = { delete?.invoke() }) {
                        Icon(Icons.Filled.Delete, tr(R.string.terminal_shortcut_delete), tint = colors.error)
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.text_cancel)) } },
        confirmButton = {
            Button(onClick = {
                val primary = checkNotNull(tap)
                save(TerminalShortcut(id, name.trim().ifEmpty { primary.label }, primary, hold, startRow))
            }, enabled = tap != null) { Text(tr(R.string.text_save)) }
        },
    )
    gesture?.let { action ->
        val isHold = action == ShortcutGesture.Hold
        ChooseShortcutChord(if (isHold) hold else tap, isHold, { gesture = null }) {
            if (isHold) hold = it else tap = it
            gesture = null
        }
    }
}

private enum class KeyGroup(val title: Int) {
    Editing(R.string.terminal_key_group_editing), Letters(R.string.terminal_key_group_letters),
    Symbols(R.string.terminal_key_group_symbols), Functions(R.string.terminal_key_group_functions);

    val keys get() = when (this) {
        Editing -> TerminalKeyCatalog.editing
        Letters -> TerminalKeyCatalog.letters
        Symbols -> TerminalKeyCatalog.numbers + TerminalKeyCatalog.symbols
        Functions -> TerminalKeyCatalog.functions
    }
}

@Composable
private fun ChooseShortcutChord(current: TerminalChord?, isHold: Boolean, close: () -> Unit,
    save: (TerminalChord?) -> Unit) {
    var keyCode by rememberSaveable(current) { mutableStateOf(current?.key) }
    var modifiers by rememberSaveable(current) { mutableStateOf(current?.modifiers ?: 0) }
    var group by rememberSaveable {
        mutableStateOf(KeyGroup.entries.firstOrNull { page -> current?.key?.let { it in page.keys } == true }
            ?: KeyGroup.Editing)
    }
    val chord = TerminalChord(keyCode, modifiers)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr(if (isHold) R.string.terminal_shortcut_hold else R.string.terminal_shortcut_tap)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(10.dp), contentAlignment = Alignment.Center) {
                        Text(if (chord.assigned) chord.label else tr(R.string.terminal_shortcut_choose),
                            style = MaterialTheme.typography.titleMedium)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (modifier in TerminalModifier.entries) {
                        val checked = modifiers and modifier.mask != 0
                        FilterChip(checked, { modifiers = modifiers xor modifier.mask }, label = { Text(modifier.label) },
                            leadingIcon = if (checked) { { Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) } } else null)
                    }
                }
                if (chord.assigned && chord.key == null)
                    Text(tr(R.string.terminal_shortcut_latch), style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (page in KeyGroup.entries) FilterChip(page == group, { group = page }, label = { Text(tr(page.title)) })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((code, label) in group.keys) {
                        FilterChip(code == keyCode, { keyCode = code.takeIf { it != keyCode } }, label = { Text(label) })
                    }
                }
                if (isHold && current != null)
                    TextButton(onClick = { save(null) }) { Text(tr(R.string.terminal_shortcut_clear_hold)) }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.text_cancel)) } },
        confirmButton = { FilledTonalButton(onClick = { save(chord) }, enabled = chord.assigned) { Text(tr(R.string.text_save)) } },
    )
}
