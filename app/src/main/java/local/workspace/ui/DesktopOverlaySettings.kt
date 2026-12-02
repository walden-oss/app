package local.workspace.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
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
import local.workspace.R
import local.workspace.WorkspaceController
import local.workspace.model.DesktopOverlayAppearance
import local.workspace.model.DesktopPreferences
import local.workspace.model.corner
import local.workspace.tr

@Composable
internal fun DesktopOverlaySettings(
    controller: WorkspaceController,
    overlay: DesktopOverlayAppearance,
    desktop: DesktopPreferences,
    saveDesktop: (DesktopPreferences) -> Unit,
    editShortcuts: () -> Unit,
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
    val handle = overlay.handleCorner ?: desktop.toolbarEdge.corner
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPanel(tr(R.string.desktop_overlay_placement)) {
            BoxWithConstraints(Modifier.fillMaxWidth().height(156.dp).clip(MaterialTheme.shapes.large)
                .background(Brush.linearGradient(listOf(colors.surfaceContainerHighest, colors.primaryContainer)))
                .padding(6.dp)) {
                val collisionGap = if (handle == overlay.shortcutsCorner) desktopHandleSize + 4.dp else 0.dp
                BoxWithConstraints(Modifier.fillMaxSize().padding(
                    top = if (overlay.shortcutsCorner.onTop) collisionGap else 0.dp,
                    bottom = if (overlay.shortcutsCorner.onTop) 0.dp else collisionGap,
                )) {
                    DesktopShortcutWindow(overlay.shortcuts, overlay.shortcutsCorner, { corner ->
                        focusShortcuts = true
                        save { it.copy(shortcutsCorner = corner) }
                    }, input = null, editPreview = editShortcuts)
                }
                CornerDock(handle, { corner ->
                    focusShortcuts = false
                    save { it.copy(handleCorner = corner) }
                }) { grip ->
                    DesktopHandle(overlay.iconRevision, grip, onClick = { if (!importing) chooseIcon() })
                }
            }
            ChoiceGroup(listOf(false, true), focusShortcuts, { focusShortcuts = it }) {
                Text(tr(if (it) R.string.desktop_shortcuts_window else R.string.desktop_controls), maxLines = 1)
            }
            CornerButtons(if (focusShortcuts) overlay.shortcutsCorner else handle) { corner ->
                save { if (focusShortcuts) it.copy(shortcutsCorner = corner) else it.copy(handleCorner = corner) }
            }
        }
        SettingsPanel(tr(R.string.desktop_controls)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = chooseIcon, label = { Text(tr(R.string.desktop_choose_icon)) }, enabled = !importing)
                if (overlay.iconRevision.isNotBlank()) AssistChip(onClick = { save { it.copy(iconRevision = "") } },
                    label = { Text(tr(R.string.text_reset_to_default)) }, enabled = !importing)
            }
            ToggleRow(tr(R.string.desktop_open_controls_at_start), "", desktop.toolbarInitiallyVisible) {
                saveDesktop(desktop.copy(toolbarInitiallyVisible = it))
            }
            CatalogSelect(tr(R.string.desktop_idle_opacity), desktop.handleIdleOpacity,
                listOf(20, 35, 50, 65, 75), { "$it%" }) {
                saveDesktop(desktop.copy(handleIdleOpacity = it))
            }
        }
        SettingsPanel(tr(R.string.desktop_shortcuts_window)) {
            ToggleRow(tr(R.string.text_extra_keys), "", desktop.toolbarEnabled) {
                saveDesktop(desktop.copy(toolbarEnabled = it))
            }
            SettingAction(tr(R.string.desktop_configure_shortcuts), tr(R.string.terminal_shortcuts_summary), onClick = editShortcuts)
        }
    }
}
