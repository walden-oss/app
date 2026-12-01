package local.workspace.terminal

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import local.workspace.R
import local.workspace.model.TerminalShortcut
import local.workspace.tr

internal val terminalTouchKeysHeight = 52.dp

@Composable
internal fun TerminalTouchKeys(
    shortcuts: List<TerminalShortcut>,
    onKeyboard: (() -> Unit)?,
    onTap: (TerminalShortcut) -> Unit,
    onHold: (TerminalShortcut) -> Unit,
    modifier: Modifier = Modifier,
    meta: Int = 0,
    selectedId: String? = null,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier.padding(horizontal = 4.dp, vertical = 2.dp), shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainerHigh, contentColor = colors.onSurface) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            val keyboardLabel = tr(R.string.workspace_soft_keyboard)
            IconButton(onClick = { onKeyboard?.invoke() }, enabled = enabled && onKeyboard != null,
                modifier = Modifier.semantics { contentDescription = keyboardLabel }) {
                TerminalKeyboardGlyph(colors.onSurface, Modifier.size(20.dp))
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (shortcut in shortcuts) key(shortcut.id) {
                    val latch = shortcut.tap.key == null
                    val active = selectedId == shortcut.id || latch && meta and shortcut.tap.modifiers == shortcut.tap.modifiers
                    val title = shortcut.description
                    val hold = shortcut.hold
                    Surface(shape = MaterialTheme.shapes.medium,
                        color = if (active) colors.primaryContainer else colors.surfaceContainerHigh,
                        contentColor = if (active) colors.onPrimaryContainer else colors.onSurface) {
                        Box(Modifier.minimumInteractiveComponentSize().clip(MaterialTheme.shapes.medium)
                            .combinedClickable(enabled = enabled, role = Role.Button,
                                onClick = { onTap(shortcut) },
                                onLongClickLabel = hold?.let { tr(R.string.terminal_shortcut_hold_action, it.label) },
                                onLongClick = hold?.let { { onHold(shortcut) } })
                            .semantics {
                                contentDescription = title
                                if (latch || selectedId != null) selected = active
                            }.padding(horizontal = 8.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                            Text(shortcut.name, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
