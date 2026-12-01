package local.workspace.terminal

import android.view.KeyEvent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import local.workspace.R
import local.workspace.tr

internal val terminalTouchKeysHeight = 52.dp

private data class TouchKey(val label: String, val code: Int, val name: Int = 0, val meta: Int = 0)

private val touchKeys = listOf(
    TouchKey("Esc", KeyEvent.KEYCODE_ESCAPE), TouchKey("Tab", KeyEvent.KEYCODE_TAB),
    TouchKey("Ctrl", KeyEvent.KEYCODE_CTRL_LEFT), TouchKey("Alt", KeyEvent.KEYCODE_ALT_LEFT),
    TouchKey("←", KeyEvent.KEYCODE_DPAD_LEFT, R.string.key_left), TouchKey("↑", KeyEvent.KEYCODE_DPAD_UP, R.string.key_up),
    TouchKey("↓", KeyEvent.KEYCODE_DPAD_DOWN, R.string.key_down), TouchKey("→", KeyEvent.KEYCODE_DPAD_RIGHT, R.string.key_right),
    TouchKey("↵", KeyEvent.KEYCODE_ENTER, R.string.key_enter), TouchKey("^C", KeyEvent.KEYCODE_C, R.string.key_interrupt, KeyEvent.META_CTRL_ON),
    TouchKey("Home", KeyEvent.KEYCODE_MOVE_HOME), TouchKey("End", KeyEvent.KEYCODE_MOVE_END),
    TouchKey("PgUp", KeyEvent.KEYCODE_PAGE_UP), TouchKey("PgDn", KeyEvent.KEYCODE_PAGE_DOWN),
)

@Composable
internal fun TerminalTouchKeys(terminal: TerminalView?, meta: Int, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier.padding(horizontal = 4.dp, vertical = 2.dp), shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerHigh, contentColor = colors.onSurface) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            val keyboardLabel = tr(R.string.workspace_soft_keyboard)
            IconButton(onClick = { terminal?.toggleKeyboard() }, enabled = terminal != null,
                modifier = Modifier.semantics { contentDescription = keyboardLabel }) {
                TerminalKeyboardGlyph(colors.onSurface, Modifier.size(20.dp))
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                for (key in touchKeys) {
                    val flag = when (key.code) {
                        KeyEvent.KEYCODE_CTRL_LEFT -> KeyEvent.META_CTRL_ON
                        KeyEvent.KEYCODE_ALT_LEFT -> KeyEvent.META_ALT_ON
                        else -> 0
                    }
                    val active = meta and flag != 0
                    val title = if (key.name == 0) key.label else tr(key.name)
                    Surface(onClick = {
                        if (flag != 0) terminal?.toggleModifier(flag) else terminal?.tapTouchKey(key.code, key.meta)
                    }, enabled = terminal != null, modifier = Modifier.semantics {
                        if (flag != 0) selected = active
                        contentDescription = title
                    }, shape = RoundedCornerShape(10.dp),
                        color = if (active) colors.primaryContainer else colors.surfaceContainerHigh,
                        contentColor = if (active) colors.onPrimaryContainer else colors.onSurface) {
                        Text(key.label, Modifier.padding(horizontal = 9.dp, vertical = 14.dp),
                            style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
            }
        }
    }
}
