package local.workspace.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import local.workspace.R
import local.workspace.display.DesktopInputPort
import local.workspace.model.DesktopPreferences
import local.workspace.model.StatisticsPosition
import local.workspace.model.StatisticsPreferences
import local.workspace.model.ToolbarEdge
import local.workspace.terminal.TerminalKeyboardGlyph
import local.workspace.tr
import kotlin.math.roundToInt

@Composable
internal fun DesktopControlOverlay(
    input: DesktopInputPort,
    options: DesktopPreferences,
    expanded: Boolean,
    expand: (Boolean) -> Unit,
    canDisplay: Boolean,
    statistics: StatisticsPreferences,
    setStatistics: (StatisticsPreferences) -> Unit,
    close: () -> Unit,
) {
    val initialEdge = options.toolbarEdge
    var x by rememberSaveable(initialEdge) { mutableFloatStateOf(when (initialEdge) {
        ToolbarEdge.Left -> 0f
        ToolbarEdge.Right, ToolbarEdge.Top, ToolbarEdge.Bottom -> 1f
    }) }
    var y by rememberSaveable(initialEdge) { mutableFloatStateOf(when (initialEdge) {
        ToolbarEdge.Top -> 0f
        ToolbarEdge.Bottom -> 1f
        ToolbarEdge.Left, ToolbarEdge.Right -> .5f
    }) }
    var idle by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(expanded, dragging) {
        idle = false
        if (!expanded && !dragging) {
            delay(1800)
            idle = true
        }
    }
    val alpha by animateFloatAsState(if (idle) options.handleIdleOpacity / 100f else 1f, label = "desktop controls opacity")
    val click by rememberUpdatedState(expand)
    val handle = 48.dp
    val title = tr(R.string.desktop_controls)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val range = with(LocalDensity.current) {
            (maxWidth - handle).coerceAtLeast(0.dp).toPx() to (maxHeight - handle).coerceAtLeast(0.dp).toPx()
        }
        val left = x < .5f
        if (expanded) Box(Modifier.fillMaxSize()
            .clickable(interactionSource = null, indication = null, onClickLabel = tr(R.string.desktop_close_controls)) { expand(false) })
        Surface(onClick = { expand(!expanded) },
            modifier = Modifier.absoluteOffset { IntOffset((x * range.first).roundToInt(), (y * range.second).roundToInt()) }
                .size(handle).graphicsLayer { this.alpha = alpha }
                .pointerInput(range) {
                    detectDragGestures(onDragStart = {
                        dragging = true
                        click(false)
                    }, onDragEnd = { dragging = false }, onDragCancel = { dragging = false }) { change, delta ->
                        change.consume()
                        if (range.first > 0) x = (x + delta.x / range.first).coerceIn(0f, 1f)
                        if (range.second > 0) y = (y + delta.y / range.second).coerceIn(0f, 1f)
                    }
                }.semantics { contentDescription = title },
            shape = RoundedCornerShape(17.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 4.dp) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Settings, null, Modifier.size(22.dp)) }
        }
        val panelWidth = (maxWidth - 42.dp).coerceIn(150.dp, 302.dp)
        val panelHeight = maxHeight
        AnimatedVisibility(expanded,
            Modifier.align(if (left) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight),
            enter = slideInHorizontally { if (left) -it / 3 else it / 3 } + fadeIn(),
            exit = slideOutHorizontally { if (left) -it / 3 else it / 3 } + fadeOut()) {
            Surface(Modifier.width(panelWidth).heightIn(max = panelHeight).semantics { paneTitle = title },
                color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(24.dp),
                shadowElevation = 8.dp) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = { expand(false) }) {
                            Icon(Icons.Filled.Close, tr(R.string.desktop_close_controls))
                        }
                    }
                    if (canDisplay) {
                        FilledTonalButton(onClick = { expand(false); input.toggleIme?.invoke(true) }) {
                            TerminalKeyboardGlyph(MaterialTheme.colorScheme.onSecondaryContainer, Modifier.size(18.dp))
                            Text(tr(R.string.workspace_soft_keyboard), Modifier.padding(start = 8.dp))
                        }
                        if (options.pointerCapture) TextButton(onClick = { input.releaseCapture?.invoke() }) {
                            Text(tr(R.string.desktop_release_pointer))
                        }
                        if (options.toolbarEnabled) DesktopShortcutKeys(input)
                        ToggleRow(tr(R.string.stats_overlay), "", statistics.enabled) {
                            setStatistics(statistics.copy(enabled = it))
                        }
                        if (statistics.enabled) CatalogSelect(tr(R.string.text_position), statistics.position,
                            StatisticsPosition.entries, { it.label }) { setStatistics(statistics.copy(position = it)) }
                    }
                    TextButton(onClick = close) { Text(tr(R.string.text_end_desktop), color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

private data class DesktopShortcut(val text: String, val title: Int, val codes: List<Int>)

private val desktopShortcuts = listOf(
    DesktopShortcut("Esc", 0, listOf(1)), DesktopShortcut("Tab", 0, listOf(15)),
    DesktopShortcut("↵", R.string.key_enter, listOf(28)),
    DesktopShortcut("←", R.string.key_left, listOf(105)), DesktopShortcut("↑", R.string.key_up, listOf(103)),
    DesktopShortcut("↓", R.string.key_down, listOf(108)), DesktopShortcut("→", R.string.key_right, listOf(106)),
    DesktopShortcut("^C", R.string.key_interrupt, listOf(29, 46)),
)

@Composable
private fun DesktopShortcutKeys(input: DesktopInputPort) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((label, code) in listOf("Ctrl" to 29, "Alt" to 56, "Shift" to 42, "Super" to 125)) {
            FilterChip(code in input.modifiers, onClick = { input.toggleModifier(code) }, label = { Text(label) })
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (key in desktopShortcuts) {
            val label = if (key.title == 0) key.text else tr(key.title)
            TextButton(onClick = { input.tap(*key.codes.toIntArray()) },
                modifier = Modifier.semantics { contentDescription = label }) { Text(key.text) }
        }
    }
}
