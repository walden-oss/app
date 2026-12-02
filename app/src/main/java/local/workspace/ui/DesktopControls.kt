package local.workspace.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import local.workspace.R
import local.workspace.display.DesktopInputPort
import local.workspace.model.DesktopPreferences
import local.workspace.model.StatisticsMetric
import local.workspace.model.OverlayPlacement
import local.workspace.model.StatisticsPreferences
import local.workspace.model.TerminalShortcutPreferences
import local.workspace.terminal.TerminalTouchKeys
import local.workspace.terminal.barHeight
import local.workspace.terminal.keyHeight
import local.workspace.tr

internal val desktopHandleSize = 36.dp

@Composable
internal fun DesktopHandle(iconRevision: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val icon = rememberDesktopIcon(iconRevision)
    val title = tr(R.string.desktop_controls)
    Surface(onClick = onClick, modifier = modifier.size(desktopHandleSize).semantics { contentDescription = title },
        shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 3.dp) {
        Box(contentAlignment = Alignment.Center) {
            if (icon != null) Image(icon, null, Modifier.size(24.dp))
            else Icon(Icons.Filled.MoreVert, null, Modifier.size(20.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BoxWithConstraintsScope.DesktopControlOverlay(
    input: DesktopInputPort,
    options: DesktopPreferences,
    handlePlacement: OverlayPlacement,
    placeHandle: (OverlayPlacement) -> Unit,
    snapToEdge: Boolean,
    iconRevision: String,
    expanded: Boolean,
    expand: (Boolean) -> Unit,
    canDisplay: Boolean,
    showShortcuts: Boolean,
    toggleShortcuts: () -> Unit,
    statistics: StatisticsPreferences,
    setStatistics: (StatisticsPreferences) -> Unit,
    close: () -> Unit,
    initialInsets: WindowInsets? = null,
) {
    var idle by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(expanded, dragging, handlePlacement) {
        idle = false
        if (!expanded && !dragging) {
            delay(1800)
            idle = true
        }
    }
    val alpha by animateFloatAsState(if (idle) options.handleIdleOpacity / 100f else 1f, label = "desktop controls opacity")
    val title = tr(R.string.desktop_controls)
    if (expanded) Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null,
        onClickLabel = tr(R.string.desktop_close_controls)) { expand(false) })
    EdgeDock(handlePlacement, placeHandle, snapToEdge, initialInsets = initialInsets, onDragging = {
        dragging = it
        if (it && expanded) expand(false)
    }) { grip ->
        DesktopHandle(iconRevision, grip.graphicsLayer { this.alpha = alpha }) { expand(!expanded) }
    }
    val panelWidth = minOf(maxWidth, 238.dp)
    val panelHeight = maxHeight
    val left = handlePlacement.onLeft
    AnimatedVisibility(expanded,
        Modifier.align(if (left) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight),
        enter = slideInHorizontally { if (left) -it / 3 else it / 3 } + fadeIn(),
        exit = slideOutHorizontally { if (left) -it / 3 else it / 3 } + fadeOut()) {
        var editStats by remember { mutableStateOf(false) }
        Surface(Modifier.width(panelWidth).heightIn(max = panelHeight).semantics { paneTitle = title },
            color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.large, shadowElevation = 6.dp) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val stop = tr(R.string.text_end_desktop)
                    IconButton(onClick = close, modifier = Modifier.size(36.dp).semantics { contentDescription = stop }) {
                        val color = MaterialTheme.colorScheme.error
                        Canvas(Modifier.size(13.dp)) { drawRect(color) }
                    }
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    IconButton(onClick = { expand(false) }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Filled.Close, tr(R.string.desktop_close_controls), Modifier.size(18.dp))
                    }
                }
                if (canDisplay) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        val padding = PaddingValues(horizontal = 5.dp)
                        FilledTonalButton(onClick = {
                            expand(false)
                            input.toggleIme?.invoke(true)
                        }, modifier = Modifier.weight(1f), contentPadding = padding) {
                            Text(tr(R.string.workspace_soft_keyboard), style = MaterialTheme.typography.labelMedium)
                        }
                        FilledTonalToggleButton(checked = showShortcuts, onCheckedChange = { toggleShortcuts() },
                            enabled = options.toolbarEnabled, modifier = Modifier.weight(1f), contentPadding = padding) {
                            Text(tr(R.string.desktop_virtual_keyboard), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    DesktopSidebarToggle(tr(R.string.stats_overlay), statistics.enabled, { enabled ->
                        editStats = false
                        setStatistics(statistics.copy(enabled = enabled))
                    })
                    if (statistics.enabled) {
                        val summary = tr(R.string.stats_runtime_edit)
                        Row(Modifier.fillMaxWidth().minimumInteractiveComponentSize().height(32.dp).clickable(role = Role.Button) { editStats = !editStats }
                            .semantics { stateDescription = tr(if (editStats) R.string.install_log_expanded else R.string.install_log_collapsed) }
                            .padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(summary, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                            Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(16.dp).rotate(if (editStats) 180f else 0f))
                        }
                        AnimatedVisibility(editStats) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                CornerButtons(statistics.activePreset) { setStatistics(statistics.selectPreset(it)) }
                                val fpsOnly = statistics.metrics == setOf(StatisticsMetric.Fps)
                                FilterChip(fpsOnly, {
                                    val defaults = options.statistics.metrics
                                    val restored = if (defaults == setOf(StatisticsMetric.Fps)) StatisticsMetric.entries.toSet() else defaults
                                    setStatistics(statistics.copy(metrics = if (fpsOnly) restored else setOf(StatisticsMetric.Fps)))
                                }, label = { Text(tr(R.string.stats_fps_only)) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopSidebarToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit,
    icon: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 38.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange)
        .padding(start = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        icon?.invoke()
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        Switch(checked = checked, onCheckedChange = null, modifier = Modifier.scale(.76f))
    }
}

@Composable
internal fun BoxWithConstraintsScope.DesktopShortcutWindow(
    preferences: TerminalShortcutPreferences,
    placement: OverlayPlacement,
    dock: (OverlayPlacement) -> Unit,
    snapToEdge: Boolean,
    input: DesktopInputPort?,
    editPreview: (() -> Unit)? = null,
    initialInsets: WindowInsets? = null,
) {
    val width = minOf(maxWidth * .85f, 420.dp)
    val height = minOf(maxHeight, maxOf(preferences.density.barHeight, maxHeight * .42f))
    EdgeDock(placement, dock, snapToEdge, initialInsets = initialInsets) { grip ->
        TerminalTouchKeys(preferences, onKeyboard = null,
            onTap = { if (input != null) input.applyShortcut(it.tap) else editPreview?.invoke() },
            onHold = { if (input != null) it.hold?.let(input::applyShortcut) else editPreview?.invoke() },
            modifier = Modifier.widthIn(max = width).heightIn(max = height), fillWidth = false,
            active = { input?.isShortcutLatched(it.tap) == true },
            leading = {
                Box(grip.size(width = 24.dp, height = preferences.density.keyHeight)
                    .semantics { contentDescription = tr(R.string.desktop_move_shortcuts) }, contentAlignment = Alignment.Center) {
                    ShortcutRowsGlyph(Modifier.size(12.dp))
                }
            })
    }
}

@Composable
private fun ShortcutRowsGlyph(modifier: Modifier) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val stroke = 1.5.dp.toPx()
        for (line in listOf(.24f, .5f, .76f)) {
            drawLine(color, Offset(size.width * .14f, size.height * line),
                Offset(size.width * .86f, size.height * line), stroke)
        }
    }
}
