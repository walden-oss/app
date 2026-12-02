package com.w57736e.walden.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.display.desktopGeometry
import com.w57736e.walden.display.dimensionLabel
import com.w57736e.walden.preset.GuestAction
import com.w57736e.walden.preset.GuestActionKind
import com.w57736e.walden.tr

@Composable
internal fun Home(state: WorkspaceState, controller: WorkspaceController, modifier: Modifier, dockToKeyboard: Boolean,
    onContainers: () -> Unit, onDesktop: (GuestAction) -> Unit, onConfigure: () -> Unit,
    terminal: (@Composable () -> Unit)?, onSettings: (SettingSection) -> Unit) {
    val selected = state.selected
    val report = state.readiness?.takeIf { it.distributionId == selected?.id }
    var details by rememberSaveable(selected?.id) { mutableStateOf(false) }
    var launcherId by rememberSaveable(selected?.id) { mutableStateOf<String?>(null) }
    selected?.configuration?.launch?.actions?.firstOrNull { it.kind == GuestActionKind.Launcher && it.id == launcherId }
        ?.let { AppLauncherDialog(selected, it, controller) { launcherId = null } }
    if (details && selected != null && !state.importing) {
        ReadinessDialog(state, refresh = controller::refreshReadiness, connectShizuku = controller::shizuku,
            close = { details = false })
    }
    Column(modifier) {
        val colors = MaterialTheme.colorScheme
        val statusBackground = colors.onPrimaryContainer.copy(alpha = .10f).compositeOver(colors.primaryContainer)
        val statusColors = ButtonDefaults.textButtonColors(containerColor = statusBackground,
            contentColor = colors.onPrimaryContainer, disabledContainerColor = statusBackground,
            disabledContentColor = colors.onPrimaryContainer.copy(alpha = .50f))
        WorkspaceHero(state.selected?.name ?: tr(R.string.text_run_linux), graphicMinWidth = 580.dp,
            graphic = { SettingGlyph(SettingSection.Linux, Modifier.size(44.dp)) }) {
            if (state.selected == null) {
                Button(onClick = onContainers) { Text(tr(R.string.text_open_containers)) }
            } else if (state.running) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(onClick = controller::stop) { Text(tr(R.string.text_stop_session)) }
                    for (action in state.selected.configuration.launch.orderedActions.filter { it.kind == GuestActionKind.Launcher }) {
                        FilledTonalButton(onClick = { launcherId = action.id }) { Text(action.label) }
                    }
                    if (state.terminal != null) TextButton(onClick = { details = true }, colors = statusColors) {
                        Text(tr(R.string.workspace_check_details))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.padding(start = 6.dp).size(18.dp))
                    }
                }
            } else {
                TextButton(onClick = { details = true }, enabled = !state.importing, colors = statusColors) {
                    ReadinessGlyph(report, Modifier.size(18.dp))
                    Text(tr(readinessStatus(report)), Modifier.padding(start = 8.dp))
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, tr(R.string.workspace_check_details),
                        modifier = Modifier.padding(start = 8.dp).size(18.dp))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val configuration = state.selected.configuration.launch
                    for ((label, action, primary, admin) in launchButtons(configuration, state.selected.hasNonRootAccount)) {
                        val launch = {
                            when {
                                action == null -> controller.start(admin = admin)
                                action.kind == GuestActionKind.Launcher -> launcherId = action.id
                                action.kind == GuestActionKind.Wayland -> onDesktop(action)
                                else -> controller.start(action = action)
                            }
                        }
                        val enabled = !state.importing && (action == null || report?.failed("action:" + action.id) != true)
                        if (primary) Button(onClick = launch, enabled = enabled) { Text(label) }
                        else FilledTonalButton(onClick = launch, enabled = enabled) { Text(label) }
                    }
                    if (configuration.actions.isEmpty()) TextButton(onClick = onConfigure, enabled = !state.importing) {
                        Text(tr(R.string.container_config_title))
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val count = state.settings.keyMap.size + state.settings.androidKeyMap.size
            val display = desktopGeometry(state.settings).resolve(state.settings).dimensionLabel()
            val refreshBadge = "${state.settings.refreshHz} Hz"
            val input = if (count == 0) tr(R.string.text_hardware_keys_and_touch_controls) else tr(R.string.text_1_hardware_key_mappings, count)
            if (maxWidth >= 580.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    QuickSetting(SettingSection.Display, display, Modifier.weight(1f), onSettings, refreshBadge)
                    QuickSetting(SettingSection.Input, input, Modifier.weight(1f), onSettings)
                }
            } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickSetting(SettingSection.Display, display, Modifier.fillMaxWidth(), onSettings, refreshBadge)
                QuickSetting(SettingSection.Input, input, Modifier.fillMaxWidth(), onSettings)
            }
        }
        if (terminal != null) {
            Spacer(Modifier.height(16.dp))
            if (dockToKeyboard) Spacer(Modifier.weight(1f))
            terminal()
        }
    }
}

@Composable
internal fun WorkspaceHero(title: String, graphicMinWidth: Dp = 0.dp,
    graphic: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = RoundedCornerShape(30.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val showGraphic = maxWidth >= graphicMinWidth
            Row(Modifier.fillMaxWidth().padding(25.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(title, style = MaterialTheme.typography.headlineMedium)
                    content()
                }
                if (showGraphic) {
                    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = .30f), shape = RoundedCornerShape(24.dp)) {
                        Box(Modifier.size(82.dp), contentAlignment = Alignment.Center) { graphic() }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickSetting(section: SettingSection, detail: String, modifier: Modifier, onSettings: (SettingSection) -> Unit, badge: String? = null) {
    Surface(onClick = { onSettings(section) }, modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(23.dp)) {
        Row(Modifier.fillMaxWidth().padding(15.dp), horizontalArrangement = Arrangement.spacedBy(13.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(13.dp)) {
                SettingGlyph(section, Modifier.size(44.dp).padding(10.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(section.title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            badge?.let { MetadataBadge(it) }
        }
    }
}
