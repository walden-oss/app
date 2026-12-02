package com.w57736e.walden.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings.ACTION_APP_LOCALE_SETTINGS
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.model.ThemeColorSpec
import com.w57736e.walden.model.ThemeMode
import com.w57736e.walden.model.ThemePalette
import com.w57736e.walden.model.ThemeTone
import com.w57736e.walden.tr

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppearanceSettings(state: WorkspaceState, controller: WorkspaceController, homeViewportHeight: Dp) {
    val appearance = state.appearance
    val motion = MaterialTheme.motionScheme
    val context = LocalContext.current
    val dark = useDarkTheme(appearance.mode)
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
                val surface by animateColorAsState(
                    if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                    motion.fastEffectsSpec(), label = "Theme palette surface")
                val border by animateColorAsState(
                    if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                    motion.fastEffectsSpec(), label = "Theme palette outline")
                val mark by animateFloatAsState(if (selected) 1f else 0f, motion.fastEffectsSpec(),
                    label = "Theme palette mark")
                Surface(onClick = { controller.saveAppearance(appearance.copy(palette = palette)) },
                    modifier = Modifier.semantics { this.selected = selected },
                    shape = RoundedCornerShape(16.dp),
                    color = surface, border = BorderStroke(1.dp, border)) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.clip(RoundedCornerShape(10.dp))) {
                                for (color in listOf(preview.primary, preview.primaryContainer, preview.tertiary, preview.surface))
                                    Box(Modifier.size(16.dp, 20.dp).background(color))
                            }
                            Icon(Icons.Default.Check, contentDescription = null, Modifier.size(16.dp).alpha(mark))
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

    TerminalAppearanceSettings(state, controller, homeViewportHeight) { terminalImport.launch(arrayOf("*/*")) }

    SettingsPanel(tr(R.string.appearance_fonts)) {
        CatalogSelect(tr(R.string.font_interface), appearance.interfaceFont,
            listOf("", "serif", "monospace") + state.fonts.map { it.id }, { id ->
                when (id) {
                    "serif" -> tr(R.string.font_serif)
                    "monospace" -> tr(R.string.font_monospace)
                    else -> state.fonts.firstOrNull { it.id == id }?.label ?: tr(R.string.font_system_default)
                }
            }) { controller.saveAppearance(appearance.copy(interfaceFont = it)) }
        TextButton(onClick = { interfaceImport.launch(arrayOf("*/*")) }, enabled = state.fontProgress == null) {
            Text(tr(R.string.font_import))
        }
    }
    SettingsPanel(tr(R.string.workspace_language)) {
        TextButton(onClick = {
            context.startActivity(Intent(ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        }) { Text(tr(R.string.workspace_language)) }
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

@Composable
private fun ThemeButtonGroup(current: ThemeMode, change: (ThemeMode) -> Unit) {
    ChoiceGroup(ThemeMode.entries, current, change) { mode ->
        ThemeModeIcon(mode)
        Text(tr(mode.title()), Modifier.padding(start = 6.dp), maxLines = 1)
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
