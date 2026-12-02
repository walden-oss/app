package com.w57736e.walden.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.model.DesktopOverlayAppearance
import com.w57736e.walden.model.DesktopPreferences
import com.w57736e.walden.model.StatisticsPosition
import com.w57736e.walden.model.TerminalShortcutPreferences
import com.w57736e.walden.model.corner
import com.w57736e.walden.model.placement
import com.w57736e.walden.tr

@Composable
internal fun DesktopOverlaySettings(
    controller: WorkspaceController,
    overlay: DesktopOverlayAppearance,
    terminalShortcuts: TerminalShortcutPreferences,
    desktop: DesktopPreferences,
    saveDesktop: (DesktopPreferences) -> Unit,
    editShortcuts: () -> Unit,
    editTerminalShortcuts: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var focusShortcuts by rememberSaveable { mutableStateOf(false) }
    fun save(change: (DesktopOverlayAppearance) -> DesktopOverlayAppearance) {
        val appearance = controller.state.value.appearance
        controller.saveAppearance(appearance.copy(desktopOverlays = change(appearance.desktopOverlays)))
    }
    val pickIcon = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importing = true
            try {
                val revision = importDesktopIcon(context, uri)
                save { it.copy(iconRevision = revision) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                controller.message(tr(R.string.desktop_icon_import_error))
            } finally {
                importing = false
            }
        }
    }
    val chooseIcon = { pickIcon.launch(arrayOf("image/png", "image/svg+xml", "application/octet-stream")) }
    val handle = overlay.handlePlacement ?: (overlay.handleCorner ?: desktop.toolbarEdge.corner).placement
    val shortcuts = overlay.shortcutsPlacement ?: overlay.shortcutsCorner.placement
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPanel(tr(R.string.desktop_overlay_placement)) {
            BoxWithConstraints(Modifier.fillMaxWidth().height(156.dp).clip(MaterialTheme.shapes.large)
                .background(Brush.linearGradient(listOf(colors.surfaceContainerHighest, colors.primaryContainer)))
                .padding(6.dp)) {
                DesktopShortcutWindow(overlay.shortcutKeys(terminalShortcuts), shortcuts, { placement ->
                    focusShortcuts = true
                    save { it.copy(shortcutsPlacement = placement) }
                }, overlay.snapToEdge, input = null,
                    editPreview = if (overlay.shareTerminalShortcuts) editTerminalShortcuts else editShortcuts)
                EdgeDock(handle, { placement ->
                    focusShortcuts = false
                    save { it.copy(handlePlacement = placement) }
                }, overlay.snapToEdge) { grip ->
                    DesktopHandle(overlay.iconRevision, grip, onClick = { if (!importing) chooseIcon() })
                }
            }
            ChoiceGroup(listOf(false, true), focusShortcuts, { focusShortcuts = it }) {
                Text(tr(if (it) R.string.desktop_shortcuts_window else R.string.desktop_controls), maxLines = 1)
            }
            val previewed = if (focusShortcuts) shortcuts else handle
            CornerButtons(StatisticsPosition.entries.firstOrNull { it.placement == previewed }) { corner ->
                save { if (focusShortcuts) it.copy(shortcutsCorner = corner, shortcutsPlacement = null)
                    else it.copy(handleCorner = corner, handlePlacement = null) }
            }
            ToggleRow(tr(R.string.desktop_snap_to_edge), "", overlay.snapToEdge) { snap ->
                save { it.copy(snapToEdge = snap) }
            }
            ToggleRow(tr(R.string.desktop_remember_overlays), "", desktop.rememberOverlays) {
                saveDesktop(desktop.copy(rememberOverlays = it))
            }
        }
        SettingsPanel(tr(R.string.desktop_controls)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = chooseIcon, label = { Text(tr(R.string.desktop_choose_icon)) }, enabled = !importing)
                if (overlay.iconRevision.isNotBlank()) AssistChip(onClick = { save { it.copy(iconRevision = "") } },
                    label = { Text(tr(R.string.text_reset_to_default)) }, enabled = !importing)
            }
            DesktopControlVisibility(desktop, saveDesktop)
            CatalogSelect(tr(R.string.desktop_idle_opacity), desktop.handleIdleOpacity,
                listOf(20, 35, 50, 65, 75), { "$it%" }) {
                saveDesktop(desktop.copy(handleIdleOpacity = it))
            }
        }
        SettingsPanel(tr(R.string.desktop_shortcuts_window)) {
            ToggleRow(tr(R.string.text_extra_keys), "", desktop.toolbarEnabled) {
                saveDesktop(desktop.copy(toolbarEnabled = it))
            }
            ToggleRow(tr(R.string.desktop_share_terminal_shortcuts), "", overlay.shareTerminalShortcuts) { shared ->
                save { it.copy(shareTerminalShortcuts = shared) }
            }
            if (!overlay.shareTerminalShortcuts)
                SettingAction(tr(R.string.desktop_configure_shortcuts), tr(R.string.terminal_shortcuts_summary), onClick = editShortcuts)
        }
    }
}

@Composable
internal fun DesktopControlVisibility(desktop: DesktopPreferences, save: (DesktopPreferences) -> Unit) {
    ToggleRow(tr(R.string.desktop_enable_controls), "", desktop.controlsEnabled) { save(desktop.copy(controlsEnabled = it)) }
    if (desktop.controlsEnabled) ToggleRow(tr(R.string.desktop_open_controls_at_start), "", desktop.toolbarInitiallyVisible) {
        save(desktop.copy(toolbarInitiallyVisible = it))
    }
}
