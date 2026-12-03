package com.w57736e.walden.ui

import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.w57736e.walden.R
import com.w57736e.walden.display.DesktopGeometry
import com.w57736e.walden.display.desktopGeometry
import com.w57736e.walden.display.dimensionLabel
import com.w57736e.walden.display.followsWindow
import com.w57736e.walden.model.DesktopPresentation
import com.w57736e.walden.model.DisplayPath
import com.w57736e.walden.model.Settings
import com.w57736e.walden.model.StatisticsPreferences
import com.w57736e.walden.tr

@Composable
internal fun DisplaySettings(settings: Settings, detectedScale: Int, save: (Settings) -> Unit) {
    val context = LocalContext.current
    val supportsPip = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }
    var dialogue by rememberSaveable { mutableStateOf<DisplayDialog?>(null) }
    val geometry = desktopGeometry(settings)
    val resolution = geometry.resolve(settings)
    val presets = remember(geometry, settings.desktop.renderScale) {
        (listOf(100, 90, 80, 75, 67, 60, 50, 40, 33) + settings.desktop.renderScale)
            .distinct().sortedDescending().map { it to geometry.scaled(it) }.distinctBy { it.second }
    }
    SettingsPanel(tr(R.string.text_desktop_output)) {
        val resolutionLabel = when {
            settings.followsWindow -> R.string.desktop_window_resolution
            settings.dimensions == null && settings.desktop.renderScale == 100 -> R.string.text_native_resolution
            else -> R.string.text_guest_resolution
        }
        DisplayPreview(resolution, settings.refreshHz, tr(resolutionLabel))
        Text(tr(R.string.text_guest_resolution), style = MaterialTheme.typography.titleSmall)
        if (settings.display != DisplayPath.Headless) {
            ToggleRow(tr(R.string.desktop_follow_window), "", settings.followsWindow) {
                save(settings.copy(desktop = settings.desktop.copy(followWindow = it)))
            }
        }
        if (!settings.followsWindow) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((percent, size) in presets) {
                val selected = settings.dimensions == null && size == resolution
                FilterChip(selected, onClick = { save(settings.copy(resolution = "native",
                    desktop = settings.desktop.copy(renderScale = percent, followWindow = false))) }, label = {
                    Text(if (percent == 100) tr(R.string.desktop_device_native) else size.dimensionLabel())
                })
            }
            FilterChip(settings.dimensions != null,
                onClick = { dialogue = DisplayDialog.Resolution },
                label = { Text(tr(R.string.text_custom)) })
        }
        if (settings.display != DisplayPath.Headless) {
            Text(tr(R.string.desktop_presentation), style = MaterialTheme.typography.titleSmall)
            ChoiceGroup(DesktopPresentation.entries, settings.desktop.presentation, { mode ->
                save(settings.copy(desktop = settings.desktop.copy(presentation = mode)))
            }) { Text(it.label) }
            if (settings.desktop.presentation == DesktopPresentation.Pixels)
                Text(tr(R.string.desktop_pan_pixels), style = MaterialTheme.typography.bodySmall)
        }
        Text(tr(R.string.workspace_guest_refresh_rate), style = MaterialTheme.typography.titleSmall)
        geometry.activeRefreshHz?.let {
            Text(tr(R.string.workspace_android_active_refresh_rate, it), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val rates = geometry.refreshRates
            for (rate in rates) {
                FilterChip(settings.refreshHz == rate, onClick = { save(settings.copy(refreshHz = rate)) },
                    label = { Text("$rate Hz") })
            }
            FilterChip(settings.refreshHz !in rates, onClick = { dialogue = DisplayDialog.Refresh },
                label = { Text(if (settings.refreshHz in rates) tr(R.string.text_custom) else "${settings.refreshHz} Hz") })
        }
    }
    if (settings.display != DisplayPath.Headless) {
        val stats = settings.desktop.statistics
        fun update(options: StatisticsPreferences) =
            save(settings.copy(desktop = settings.desktop.copy(statistics = options)))
        SettingsPanel(tr(R.string.stats_overlay)) {
            ToggleRow(tr(R.string.stats_show_overlay), "", stats.enabled) { update(stats.copy(enabled = it)) }
            ExpandableSettings(stats.enabled) { StatisticsControls(stats, ::update) }
        }
    }
    SettingsPanel(tr(R.string.text_display_behavior)) {
        ToggleRow(tr(R.string.desktop_show_launch_log), "", settings.desktop.showLaunchLog) {
            save(settings.copy(desktop = settings.desktop.copy(showLaunchLog = it)))
        }
        ToggleRow(tr(R.string.text_headless), "", settings.display == DisplayPath.Headless) {
            save(settings.copy(display = if (it) DisplayPath.Headless else DisplayPath.DirectSurface))
        }
        CatalogSelect(tr(R.string.desktop_interface_scale), settings.desktop.outputScale,
            (listOf(0, 50, 75, 100, 125, 150, 175, 200, 250, 300, 400) + settings.desktop.outputScale + detectedScale).distinct().sorted(),
            { if (it == 0) tr(R.string.desktop_auto_scale, detectedScale) else "$it%" }) {
            save(settings.copy(desktop = settings.desktop.copy(outputScale = it)))
        }
        if (settings.followsWindow || settings.dimensions == null) CatalogSelect(tr(R.string.workspace_render_scale), settings.desktop.renderScale,
            listOf(30, 50, 75, 100, 125, 150, 200, 250, 300), { "$it%" }) {
            save(settings.copy(desktop = settings.desktop.copy(renderScale = it,
                followWindow = if (settings.display == DisplayPath.Headless) settings.desktop.followWindow else settings.followsWindow)))
        }
        ToggleRow(tr(R.string.text_fullscreen), "", settings.fullscreen) {
            save(settings.copy(fullscreen = it))
        }
        ToggleRow(tr(R.string.text_hdr_output), "", settings.hdr) {
            save(settings.copy(hdr = it))
        }
        ToggleRow(tr(R.string.text_keep_screen_awake), "", settings.desktop.keepAwake) {
            save(settings.copy(desktop = settings.desktop.copy(keepAwake = it)))
        }
        ToggleRow(tr(R.string.text_avoid_display_cutout), "", settings.desktop.avoidCutout) {
            save(settings.copy(desktop = settings.desktop.copy(avoidCutout = it)))
        }
        if (supportsPip) ToggleRow(tr(R.string.workspace_picture_in_picture), "", settings.desktop.pictureInPicture) {
            save(settings.copy(desktop = settings.desktop.copy(pictureInPicture = it)))
        }
        Text(tr(R.string.text_screen_orientation), style = MaterialTheme.typography.titleSmall)
        OrientationChoices(settings.desktop.orientation) {
            save(settings.copy(desktop = settings.desktop.copy(orientation = it)))
        }
        SettingAction(tr(R.string.text_buffers_and_display_mode),
            if (settings.frameCapHz == 0) tr(R.string.text_follow_refresh_rate) else tr(R.string.text_cap_1_hz, settings.frameCapHz),
            badge = tr(R.string.text_1_buffers, settings.buffers),
            onClick = { dialogue = DisplayDialog.Buffers })
    }
    when (dialogue) {
        DisplayDialog.Resolution -> ResolutionEditor(settings, geometry, { dialogue = null }) { (w, h) ->
            save(settings.copy(resolution = "${w}x${h}", desktop = settings.desktop.copy(followWindow = false)))
            dialogue = null
        }
        DisplayDialog.Refresh -> EditDialog(tr(R.string.text_custom_refresh_rate),
            listOf(EditField(tr(R.string.text_refresh_rate_hz), settings.refreshHz.toString(), numeric = true)), { dialogue = null }) { (value) ->
            settings.copy(refreshHz = value.toInt()).validate().also(save)
        }
        DisplayDialog.Buffers -> BufferSettingsDialog(settings, editFrameCap = true, { dialogue = null }, save)
        null -> Unit
    }
}

private enum class DisplayDialog { Resolution, Refresh, Buffers }

@Composable
internal fun BufferSettingsDialog(settings: Settings, editFrameCap: Boolean, close: () -> Unit, save: (Settings) -> Unit) {
    var buffers by rememberSaveable { mutableStateOf(settings.buffers.coerceIn(2, 8)) }
    val fields = listOfNotNull(
        if (editFrameCap) EditField(tr(R.string.text_frame_cap_hz), settings.frameCapHz.toString(),
            tr(R.string.text_0_follows_the_refresh_rate), numeric = true) else null,
        EditField(tr(R.string.text_android_display_mode_id), settings.displayModeId.toString(),
            tr(R.string.text_0_uses_the_system_default), numeric = true),
    )
    EditDialog(tr(R.string.text_buffers_and_display_mode), fields, close, leadingContent = {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(tr(R.string.text_number_of_buffers), style = MaterialTheme.typography.titleSmall)
            Text(buffers.toString(), style = MaterialTheme.typography.labelLarge)
        }
        Slider(buffers.toFloat(), { buffers = it.roundToInt() }, valueRange = 2f..8f, steps = 5)
    }) { values ->
        val cap = if (editFrameCap) values.first().toInt() else settings.frameCapHz
        save(settings.copy(frameCapHz = cap, buffers = buffers, displayModeId = values.last().toInt()).validate())
    }
}

@Composable
internal fun ResolutionEditor(settings: Settings, geometry: DesktopGeometry, close: () -> Unit, save: (Pair<Int, Int>) -> Unit) {
    val initial = geometry.resolve(settings)
    var width by rememberSaveable { mutableStateOf(initial.first.toString()) }
    var height by rememberSaveable { mutableStateOf(initial.second.toString()) }
    val parsed = (width.toIntOrNull() ?: 0) to (height.toIntOrNull() ?: 0)
    val valid = parsed.first in 1..9999 && parsed.second in 1..9999
    val size = parsed.takeIf { valid }?.let(geometry::orient)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr(R.string.text_custom_resolution)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    SettingsField(width, { if (it.length <= 4 && it.all { ch -> ch in '0'..'9' }) width = it },
                        modifier = Modifier.weight(1f), label = { Text(tr(R.string.workspace_resolution_width)) },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next))
                    Text("×", style = MaterialTheme.typography.titleMedium)
                    SettingsField(height, { if (it.length <= 4 && it.all { ch -> ch in '0'..'9' }) height = it },
                        modifier = Modifier.weight(1f), label = { Text(tr(R.string.workspace_resolution_height)) },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done))
                }
                DisplayPreview(size ?: initial, settings.refreshHz, tr(R.string.text_guest_resolution))
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { size?.let(save) }) { Text(tr(R.string.text_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.text_cancel)) } },
    )
}

@Composable
private fun DisplayPreview(size: Pair<Int, Int>, refreshHz: Int, resolutionLabel: String) {
    val (width, height) = size
    val ratio = width.toFloat() / height
    val palette = MaterialTheme.colorScheme
    Surface(
        color = palette.primaryContainer,
        contentColor = palette.onPrimaryContainer,
        shape = RoundedCornerShape(22.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(size.dimensionLabel(), style = MaterialTheme.typography.titleLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("$refreshHz Hz", style = MaterialTheme.typography.labelMedium)
                    Text(resolutionLabel, style = MaterialTheme.typography.labelMedium)
                }
            }
            BoxWithConstraints(Modifier.weight(1f).height(112.dp), contentAlignment = Alignment.Center) {
                val fitWidth = minOf(maxWidth, maxHeight * ratio)
                val fitHeight = fitWidth / ratio
                Surface(
                    Modifier.size(fitWidth.coerceAtLeast(1.dp), fitHeight.coerceAtLeast(1.dp)),
                    shape = RoundedCornerShape(12.dp),
                    color = palette.surface,
                ) {
                    Box(Modifier.padding(5.dp).background(palette.secondaryContainer, RoundedCornerShape(8.dp))) {
                        Row(Modifier.fillMaxWidth().padding(7.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.weight(2f).height(6.dp).background(palette.primary, RoundedCornerShape(3.dp)))
                            Spacer(Modifier.weight(1f))
                            Box(Modifier.weight(.45f).height(6.dp).background(palette.tertiary, RoundedCornerShape(3.dp)))
                        }
                    }
                }
            }
        }
    }
}
