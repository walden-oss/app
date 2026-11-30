package local.workspace.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings.ACTION_APP_LOCALE_SETTINGS
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import local.workspace.R
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.font.NerdFont
import local.workspace.model.ThemeMode
import local.workspace.model.ThemePalette
import local.workspace.model.ThemeTone
import local.workspace.tr

@Composable
internal fun AppearanceSettings(state: WorkspaceState, controller: WorkspaceController) {
    val appearance = state.appearance
    val context = LocalContext.current
    val dark = useDarkTheme(appearance.mode)
    var download by remember { mutableStateOf(false) }
    val terminalImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.importFont(uri, terminal = true)
    }
    val interfaceImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.importFont(uri, terminal = false)
    }
    SettingsPanel(tr(R.string.appearance_theme)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (mode in ThemeMode.entries)
                FilterChip(appearance.mode == mode, { controller.saveAppearance(appearance.copy(mode = mode)) },
                    label = { Text(tr(mode.title())) })
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (palette in ThemePalette.entries) {
                val selected = appearance.palette == palette
                val preview = workspaceColors(palette, appearance.tone, dark)
                Surface(onClick = { controller.saveAppearance(appearance.copy(palette = palette)) },
                    modifier = Modifier.semantics { this.selected = selected },
                    shape = RoundedCornerShape(16.dp),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                    border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.clip(RoundedCornerShape(10.dp))) {
                                for (color in listOf(preview.primary, preview.primaryContainer, preview.tertiary, preview.surface))
                                    Box(Modifier.size(16.dp, 20.dp).background(color))
                            }
                            if (selected) Icon(Icons.Default.Check, contentDescription = null, Modifier.size(16.dp))
                        }
                        Text(tr(palette.title()), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        CatalogSelect(tr(R.string.appearance_tone), appearance.tone, ThemeTone.entries, { tr(it.title()) }) {
            controller.saveAppearance(appearance.copy(tone = it))
        }
    }

    SettingsPanel(tr(R.string.appearance_fonts)) {
        fun fontName(id: String) = when (id) {
            "" -> tr(R.string.font_system_default)
            "serif" -> tr(R.string.font_serif)
            "monospace" -> tr(R.string.font_monospace)
            else -> state.fonts.firstOrNull { it.id == id }?.label ?: tr(R.string.font_system_default)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                CatalogSelect(tr(R.string.font_terminal), appearance.terminalFont,
                    listOf("") + state.fonts.filter { it.monospace }.map { it.id }, ::fontName) {
                    controller.saveAppearance(appearance.copy(terminalFont = it))
                }
                TextButton(onClick = { terminalImport.launch(arrayOf("*/*")) }, enabled = state.fontProgress == null) {
                    Text(tr(R.string.font_import))
                }
            }
            Column {
                CatalogSelect(tr(R.string.font_interface), appearance.interfaceFont,
                    listOf("", "serif", "monospace") + state.fonts.map { it.id }, ::fontName) {
                    controller.saveAppearance(appearance.copy(interfaceFont = it))
                }
                TextButton(onClick = { interfaceImport.launch(arrayOf("*/*")) }, enabled = state.fontProgress == null) {
                    Text(tr(R.string.font_import))
                }
            }
        }
        val terminalFace = LocalTerminalTypeface.current
        val ink = MaterialTheme.colorScheme.onSurface.toArgb()
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(14.dp)) {
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { android.widget.TextView(it) }, modifier = Modifier.fillMaxWidth().padding(12.dp),
                update = {
                    it.text = "Aa 01  ~/workspace   \uE0B0  \uF120"
                    it.typeface = terminalFace
                    it.textSize = 17f
                    it.setTextColor(ink)
                },
            )
        }
        state.fontProgress?.let {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { download = true }, enabled = state.fontProgress == null) { Text(tr(R.string.font_download_nerd)) }
    }
    SettingsPanel(tr(R.string.workspace_language)) {
        TextButton(onClick = {
            context.startActivity(Intent(ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        }) { Text(tr(R.string.workspace_language)) }
    }
    if (download) AlertDialog(onDismissRequest = { download = false },
        title = { Text(tr(R.string.font_download_nerd)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (family in NerdFont.entries) TextButton(onClick = {
                    download = false
                    controller.downloadFont(family)
                }) { Text(family.label) }
            }
        },
        confirmButton = { TextButton(onClick = { download = false }) { Text(tr(R.string.text_cancel)) } })
}

private fun ThemeMode.title() = when (this) {
    ThemeMode.Auto -> R.string.text_auto
    ThemeMode.Light -> R.string.appearance_light
    ThemeMode.Dark -> R.string.appearance_dark
}

private fun ThemePalette.title() = when (this) {
    ThemePalette.Workspace -> R.string.text_workspace
    ThemePalette.Wallpaper -> R.string.appearance_monet
    ThemePalette.Indigo -> R.string.appearance_indigo
    ThemePalette.Teal -> R.string.appearance_teal
    ThemePalette.Ochre -> R.string.appearance_ochre
    ThemePalette.Rose -> R.string.appearance_rose
}

private fun ThemeTone.title() = when (this) {
    ThemeTone.Soft -> R.string.appearance_soft
    ThemeTone.Balanced -> R.string.appearance_balanced
    ThemeTone.Vivid -> R.string.appearance_vivid
}
