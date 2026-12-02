package com.w57736e.walden.terminal

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.model.ShortcutDensity
import com.w57736e.walden.model.TerminalShortcut
import com.w57736e.walden.model.TerminalShortcutPreferences
import com.w57736e.walden.tr

internal val ShortcutDensity.keyHeight get() = if (this == ShortcutDensity.Compact) 36.dp else 48.dp
internal val ShortcutDensity.barHeight get() = keyHeight + 4.dp

@Composable
internal fun TerminalTouchKeys(
    preferences: TerminalShortcutPreferences,
    onKeyboard: (() -> Unit)?,
    onTap: (TerminalShortcut) -> Unit,
    onHold: (TerminalShortcut) -> Unit,
    modifier: Modifier = Modifier,
    active: (TerminalShortcut) -> Boolean = { false },
    selectedId: String? = null,
    enabled: Boolean = true,
    fillWidth: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val density = preferences.density
    val compact = density == ShortcutDensity.Compact
    val rows = remember(preferences.keys) {
        val groups = mutableListOf(mutableListOf<TerminalShortcut>())
        for (shortcut in preferences.keys) {
            if (shortcut.startRow && groups.last().isNotEmpty()) groups.add(mutableListOf())
            groups.last().add(shortcut)
        }
        groups
    }
    Surface(modifier, shape = if (compact) MaterialTheme.shapes.medium else MaterialTheme.shapes.large,
        color = colors.surfaceContainerHigh, contentColor = colors.onSurface) {
        Row((if (fillWidth) Modifier.fillMaxWidth() else Modifier).padding(2.dp),
            verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            if (leading != null) leading()
            else {
                val keyboardLabel = tr(R.string.workspace_soft_keyboard)
                IconButton(onClick = { onKeyboard?.invoke() }, enabled = enabled && onKeyboard != null,
                    modifier = Modifier.size(density.keyHeight).semantics { contentDescription = keyboardLabel }) {
                    TerminalKeyboardGlyph(colors.onSurface, Modifier.size(20.dp))
                }
            }
            val keyRow: @Composable (List<TerminalShortcut>) -> Unit = { shortcuts ->
                for (shortcut in shortcuts) key(shortcut.id) {
                    val highlighted = selectedId == shortcut.id || active(shortcut)
                    val hold = shortcut.hold
                    Surface(shape = MaterialTheme.shapes.small,
                        color = if (highlighted) colors.primaryContainer else colors.surfaceContainerHigh,
                        contentColor = if (highlighted) colors.onPrimaryContainer else colors.onSurface) {
                        Box(Modifier.sizeIn(minWidth = density.keyHeight, minHeight = density.keyHeight)
                            .clip(MaterialTheme.shapes.small).combinedClickable(enabled = enabled, role = Role.Button,
                                onClick = { onTap(shortcut) },
                                onLongClickLabel = hold?.let { tr(R.string.terminal_shortcut_hold_action, it.label) },
                                onLongClick = hold?.let { { onHold(shortcut) } })
                            .semantics {
                                contentDescription = shortcut.description
                                if (shortcut.tap.key == null || selectedId != null) selected = highlighted
                            }.padding(horizontal = if (compact) 5.dp else 8.dp), contentAlignment = Alignment.Center) {
                            Text(shortcut.name, style = if (compact) MaterialTheme.typography.labelMedium
                                else MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                    }
                }
            }
            val arrangement = Arrangement.spacedBy(2.dp)
            Column(if (preferences.wrap || rows.size > 1) Modifier.verticalScroll(rememberScrollState()) else Modifier,
                verticalArrangement = arrangement) {
                for (row in rows) {
                    if (preferences.wrap) {
                        FlowRow(horizontalArrangement = arrangement, verticalArrangement = arrangement) {
                            keyRow(row)
                        }
                    } else {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = arrangement) {
                            keyRow(row)
                        }
                    }
                }
            }
        }
    }
}
