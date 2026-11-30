package local.workspace.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings.ACTION_APP_LOCALE_SETTINGS
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ToggleButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import local.workspace.R
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.font.NerdFont
import local.workspace.model.ThemeColorSpec
import local.workspace.model.ThemeMode
import local.workspace.model.Appearance
import local.workspace.model.TerminalColorMode
import local.workspace.model.ThemePalette
import local.workspace.model.ThemeTone
import local.workspace.tr
import java.util.Locale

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
        ThemeButtonGroup(appearance.mode) { controller.saveAppearance(appearance.copy(mode = it)) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (palette in ThemePalette.entries) {
                val selected = appearance.palette == palette
                val preview = workspaceColors(palette, appearance.tone, appearance.colorSpec, dark)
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
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CatalogSelect(tr(R.string.appearance_tone), appearance.tone, ThemeTone.entries, { tr(it.title()) }) {
                controller.saveAppearance(appearance.copy(tone = it))
            }
            CatalogSelect(tr(R.string.appearance_color_spec), appearance.colorSpec, ThemeColorSpec.entries, {
                when (it) {
                    ThemeColorSpec.Material2021 -> "Material 2021"
                    ThemeColorSpec.Material2025 -> "Material 2025"
                }
            }) { controller.saveAppearance(appearance.copy(colorSpec = it)) }
        }
    }

    TerminalColorSettings(appearance, controller::saveAppearance)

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
        val terminalPalette = LocalTerminalPalette.current
        val ink = terminalPalette.foreground
        Surface(color = Color(terminalPalette.background), shape = RoundedCornerShape(14.dp)) {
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


@Composable
private fun TerminalColorSettings(appearance: Appearance, save: (Appearance) -> Unit) {
    val active = LocalTerminalPalette.current
    var editing by remember { mutableStateOf<Int?>(null) }
    fun colorLabel(index: Int) = when (index) {
        0 -> tr(R.string.terminal_color_foreground)
        1 -> tr(R.string.terminal_color_background)
        2 -> tr(R.string.terminal_color_cursor)
        else -> tr(R.string.terminal_color_ansi, index - 3)
    }
    SettingsPanel(tr(R.string.terminal_colors_title)) {
        CatalogSelect(tr(R.string.terminal_colors_mode), appearance.terminalColors, TerminalColorMode.entries, {
            tr(when (it) {
                TerminalColorMode.Classic -> R.string.terminal_colors_classic
                TerminalColorMode.Monet -> R.string.terminal_colors_monet
                TerminalColorMode.Custom -> R.string.terminal_colors_custom
            })
        }) { mode ->
            save(appearance.copy(terminalColors = mode,
                customTerminalPalette = if (mode == TerminalColorMode.Custom) appearance.customTerminalPalette ?: active
                else appearance.customTerminalPalette))
        }
        val palette = active.colors()
        if (appearance.terminalColors == TerminalColorMode.Custom) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                palette.forEachIndexed { index, entry ->
                    val color = Color(entry)
                    val label = colorLabel(index)
                    Surface(onClick = { editing = index },
                        modifier = Modifier.semantics { contentDescription = label },
                        color = color, shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Box(Modifier.height(48.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                            Text(if (index < 3) label else (index - 3).toString(),
                                color = if (color.luminance() > .179f) Color.Black else Color.White,
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().height(24.dp).clip(RoundedCornerShape(12.dp))) {
                for (entry in palette) Box(Modifier.weight(1f).height(24.dp).background(Color(entry)))
            }
        }
    }
    editing?.let { index ->
        val current = String.format(Locale.ROOT, "#%06X", active.colors()[index] and 0xffffff)
        EditDialog(colorLabel(index), listOf(EditField(tr(R.string.terminal_color_hex), current)), { editing = null }) {
            val hex = it.single().trim().removePrefix("#")
            require(hex.length == 6 && hex.all { digit -> digit.isDigit() || digit.lowercaseChar() in 'a'..'f' }) {
                tr(R.string.terminal_color_hex_error)
            }
            save(appearance.copy(customTerminalPalette = active.withColor(index, hex.toInt(16) or 0xff000000.toInt())))
        }
    }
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
    ThemeTone.TonalSpot -> R.string.appearance_tonal_spot
    ThemeTone.Neutral -> R.string.appearance_neutral
    ThemeTone.Vibrant -> R.string.appearance_vivid
    ThemeTone.Expressive -> R.string.appearance_expressive
    ThemeTone.Fidelity -> R.string.appearance_fidelity
    ThemeTone.Content -> R.string.appearance_content
    ThemeTone.Monochrome -> R.string.appearance_monochrome
    ThemeTone.Rainbow -> R.string.appearance_rainbow
    ThemeTone.FruitSalad -> R.string.appearance_fruit_salad
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ThemeButtonGroup(current: ThemeMode, change: (ThemeMode) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        ThemeMode.entries.forEachIndexed { index, mode ->
            ToggleButton(
                checked = current == mode,
                onCheckedChange = { if (it) change(mode) },
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    ThemeMode.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
            ) {
                ThemeModeIcon(mode)
                Text(tr(mode.title()), Modifier.padding(start = 6.dp), maxLines = 1)
            }
        }
    }
}

@Composable
private fun ThemeModeIcon(mode: ThemeMode) {
    val ink = androidx.compose.material3.LocalContentColor.current
    Canvas(Modifier.size(18.dp)) {
        val unit = size.width / 24
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        val u = 1.65f * unit
        when (mode) {
            ThemeMode.Auto -> {
                drawCircle(ink, 8 * unit, center, style = Stroke(u))
                drawArc(ink, -90f, 180f, useCenter = true, topLeft = point(4f, 4f),
                    size = androidx.compose.ui.geometry.Size(16 * unit, 16 * unit))
            }
            ThemeMode.Light -> {
                drawCircle(ink, 4.3f * unit, center, style = Stroke(u))
                for (ray in 0..7) {
                    val angle = ray * kotlin.math.PI / 4
                    val x = kotlin.math.cos(angle).toFloat()
                    val y = kotlin.math.sin(angle).toFloat()
                    drawLine(ink, point(12 + 7 * x, 12 + 7 * y), point(12 + 9.5f * x, 12 + 9.5f * y), u)
                }
            }
            ThemeMode.Dark -> {
                val crescent = androidx.compose.ui.graphics.Path().apply {
                    moveTo(13f * unit, 3f * unit)
                    cubicTo(6f * unit, 2f * unit, 3f * unit, 7f * unit, 3f * unit, 12f * unit)
                    cubicTo(3f * unit, 21f * unit, 15f * unit, 24f * unit, 20f * unit, 16f * unit)
                    cubicTo(14f * unit, 17f * unit, 9f * unit, 10f * unit, 13f * unit, 3f * unit)
                    close()
                }
                drawPath(crescent, ink)
            }
        }
    }
}
