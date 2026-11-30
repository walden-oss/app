package local.workspace.ui

import local.workspace.R
import local.workspace.tr

import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS
import android.provider.Settings.ACTION_APP_LOCALE_SETTINGS
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.display.DesktopGeometry
import local.workspace.display.desktopGeometry
import local.workspace.display.dimensionLabel
import local.workspace.model.DisplayPath
import local.workspace.model.RuntimeMode
import local.workspace.model.Settings
import local.workspace.model.TouchMode
import local.workspace.model.DesktopOrientation
import local.workspace.model.PointerAxes
import local.workspace.model.ToolbarEdge
import local.workspace.input.DesktopKeyService

internal enum class SettingSection(private val titleId: Int, private val summaryId: Int) {
    Display(R.string.text_display_and_rendering, R.string.text_resolution_refresh_rate_and_buffers),
    Input(R.string.text_keyboard_and_touch, R.string.text_key_mapping_and_touch_input),
    Linux(R.string.text_linux_session, R.string.text_runtime_niri_and_drivers),
    Drivers(R.string.text_drivers, R.string.text_browse_and_switch_lfdev_drivers),
    Devices(R.string.text_device_bridge, R.string.text_android_status_audio_and_camera),
    Diagnostics(R.string.text_diagnostics, R.string.text_display_probes_and_frame_statistics);

    val title get() = tr(titleId)
    val summary get() = tr(summaryId)
}

@Composable
internal fun SettingsWorkspace(
    state: WorkspaceState,
    controller: WorkspaceController,
    section: SettingSection?,
    twoPane: Boolean,
    forContainer: Boolean,
    onScope: (Boolean) -> Unit,
    onSection: (SettingSection) -> Unit,
    onSave: (Settings) -> Unit,
    onKeyboard: () -> Unit,
    onDebug: () -> Unit,
) {
    val settings = if (forContainer) state.settings else state.defaults
    val runtime = if (forContainer) state.selected?.runtime(settings.runtime) ?: settings.runtime else settings.runtime
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
            FilterChip(!forContainer, { onScope(false) }, label = { Text(tr(R.string.global_settings)) })
            state.selected?.let { entry ->
                FilterChip(forContainer, { onScope(true) }, label = { Text(entry.name) })
            }
            if (forContainer && state.selectedHasOverrides) {
                var reset by remember { mutableStateOf(false) }
                TextButton(onClick = { reset = true }) { Text(tr(R.string.reset_container_settings)) }
                if (reset) AlertDialog(onDismissRequest = { reset = false },
                    title = { Text(tr(R.string.reset_container_settings)) },
                    text = { Text(tr(R.string.reset_container_settings_prompt)) },
                    confirmButton = { TextButton(onClick = { controller.resetContainerSettings(); reset = false }) { Text(tr(R.string.reset_container_settings)) } },
                    dismissButton = { TextButton(onClick = { reset = false }) { Text(tr(R.string.text_cancel)) } })
            }
        }
        if (twoPane) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Top) {
                SectionMenu(section ?: SettingSection.Display, onSection, Modifier.width(228.dp))
                SettingsDetail(state, controller, settings, runtime, forContainer, section ?: SettingSection.Display,
                    onSave, onKeyboard, onDebug, Modifier.weight(1f))
            }
        } else if (section == null) {
            SectionMenu(null, onSection, Modifier.fillMaxWidth())
        } else {
            SettingsDetail(state, controller, settings, runtime, forContainer, section, onSave, onKeyboard, onDebug, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun SectionMenu(selected: SettingSection?, select: (SettingSection) -> Unit, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (section in SettingSection.entries) {
            val active = selected == section
            Surface(onClick = { select(section) }, shape = RoundedCornerShape(17.dp),
                color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface) {
                Row(Modifier.fillMaxWidth().padding(13.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingGlyph(section, Modifier.size(23.dp))
                    Column(Modifier.weight(1f)) {
                        Text(section.title, style = MaterialTheme.typography.titleSmall)
                        Text(section.summary, style = MaterialTheme.typography.labelSmall)
                    }
                    if (!active) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsDetail(
    state: WorkspaceState, controller: WorkspaceController, settings: Settings, runtime: RuntimeMode,
    forContainer: Boolean, section: SettingSection, save: (Settings) -> Unit,
    keyboard: () -> Unit, debug: () -> Unit, modifier: Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        when (section) {
            SettingSection.Display -> DisplaySettings(settings, save)
            SettingSection.Input -> InputSettings(settings, save, keyboard)
            SettingSection.Linux -> LinuxSettings(settings, runtime, forContainer && state.selected?.chrootOnly == true, save)
            SettingSection.Drivers -> DriverSettings(state, controller, settings, forContainer, save)
            SettingSection.Devices -> DeviceSettings(settings.devices, state.shizuku, state.shizukuAuthorized,
                controller.usb, controller::shizuku, runtime) {
                save(settings.copy(devices = it))
            }
            SettingSection.Diagnostics -> DiagnosticSettings(settings, save, debug)
        }
    }
}

@Composable
private fun DisplaySettings(settings: Settings, save: (Settings) -> Unit) {
    val supportsPip = LocalContext.current.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    var dialogue by rememberSaveable { mutableStateOf<DisplayDialog?>(null) }
    val geometry = desktopGeometry(settings)
    val presets = listOf(1920 to 1280, 2560 to 1708)
    val selectedDefault = settings.dimensions?.let(geometry::orient)
    SettingsPanel(tr(R.string.text_desktop_output)) {
        DisplayPreview(geometry.resolve(settings), settings.refreshHz, settings.dimensions == null)
        Text(tr(R.string.text_guest_resolution), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(settings.dimensions == null, onClick = { save(settings.copy(resolution = "native")) },
                label = { Text(tr(R.string.text_native)) })
            for (size in presets) {
                val oriented = geometry.orient(size)
                FilterChip(selectedDefault == oriented,
                    onClick = { save(settings.copy(resolution = "${oriented.first}x${oriented.second}")) },
                    label = { Text(oriented.dimensionLabel()) })
            }
            FilterChip(selectedDefault != null && presets.none { geometry.orient(it) == selectedDefault },
                onClick = { dialogue = DisplayDialog.Resolution },
                label = { Text(tr(R.string.text_custom)) })
        }
        Text(tr(R.string.text_refresh_rate), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val rates = listOf(60, 90, 120, 144)
            for (rate in rates) {
                FilterChip(settings.refreshHz == rate, onClick = { save(settings.copy(refreshHz = rate)) },
                    label = { Text("$rate Hz") })
            }
            FilterChip(settings.refreshHz !in rates, onClick = { dialogue = DisplayDialog.Refresh },
                label = { Text(tr(R.string.text_custom)) })
        }
    }
    SettingsPanel(tr(R.string.text_display_behavior)) {
        if (settings.resolution == "native") CatalogSelect(tr(R.string.workspace_render_scale), settings.desktop.renderScale,
            listOf(30, 50, 75, 100, 125, 150, 200, 250, 300), { "$it%" }) {
            save(settings.copy(desktop = settings.desktop.copy(renderScale = it)))
        }
        ToggleRow(tr(R.string.text_fullscreen), tr(R.string.text_hide_android_system_bars_on_the_desktop), settings.fullscreen) {
            save(settings.copy(fullscreen = it))
        }
        ToggleRow(tr(R.string.text_hdr_output), tr(R.string.text_request_android_hdr_for_this_window), settings.hdr) {
            save(settings.copy(hdr = it))
        }
        ToggleRow(tr(R.string.text_keep_screen_awake), "", settings.desktop.keepAwake) {
            save(settings.copy(desktop = settings.desktop.copy(keepAwake = it)))
        }
        ToggleRow(tr(R.string.text_avoid_display_cutout), "", settings.desktop.avoidCutout) {
            save(settings.copy(desktop = settings.desktop.copy(avoidCutout = it)))
        }
        ToggleRow(tr(R.string.text_preserve_aspect_ratio), "", settings.desktop.preserveAspect) {
            save(settings.copy(desktop = settings.desktop.copy(preserveAspect = it)))
        }
        if (supportsPip) ToggleRow(tr(R.string.workspace_picture_in_picture), "", settings.desktop.pictureInPicture) {
            save(settings.copy(desktop = settings.desktop.copy(pictureInPicture = it)))
        }
        CatalogSelect(tr(R.string.text_screen_orientation), settings.desktop.orientation, DesktopOrientation.entries, { it.label }) {
            save(settings.copy(desktop = settings.desktop.copy(orientation = it)))
        }
        SettingAction(tr(R.string.text_buffers_and_display_mode), tr(R.string.text_1_buffers, settings.buffers) +
            if (settings.frameCapHz == 0) tr(R.string.text_follow_refresh_rate) else tr(R.string.text_cap_1_hz, settings.frameCapHz),
            onClick = { dialogue = DisplayDialog.Buffers })
    }
    when (dialogue) {
        DisplayDialog.Resolution -> ResolutionEditor(settings, geometry, { dialogue = null }) { (w, h) ->
            save(settings.copy(resolution = "${w}x${h}"))
            dialogue = null
        }
        DisplayDialog.Refresh -> EditDialog(tr(R.string.text_custom_refresh_rate),
            listOf(EditField(tr(R.string.text_refresh_rate_hz), settings.refreshHz.toString(), numeric = true)), { dialogue = null }) { (value) ->
            settings.copy(refreshHz = value.toInt()).validate().also(save)
        }
        DisplayDialog.Buffers -> EditDialog(tr(R.string.text_buffers_and_display_mode),
            listOf(
                EditField(tr(R.string.text_frame_cap_hz), settings.frameCapHz.toString(), tr(R.string.text_0_follows_the_refresh_rate), numeric = true),
                EditField(tr(R.string.text_number_of_buffers), settings.buffers.toString(), "2–8", numeric = true),
                EditField(tr(R.string.text_android_display_mode_id), settings.displayModeId.toString(), tr(R.string.text_0_uses_the_system_default), numeric = true),
            ), { dialogue = null }) { (cap, buffers, mode) ->
            settings.copy(frameCapHz = cap.toInt(), buffers = buffers.toInt(), displayModeId = mode.toInt()).validate().also(save)
        }
        null -> Unit
    }
}

private enum class DisplayDialog { Resolution, Refresh, Buffers }

@Composable
private fun ResolutionEditor(settings: Settings, geometry: DesktopGeometry, close: () -> Unit, save: (Pair<Int, Int>) -> Unit) {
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
                    OutlinedTextField(width, { if (it.length <= 4 && it.all { ch -> ch in '0'..'9' }) width = it },
                        modifier = Modifier.weight(1f), label = { Text(tr(R.string.workspace_resolution_width)) },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next))
                    Text("×", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(height, { if (it.length <= 4 && it.all { ch -> ch in '0'..'9' }) height = it },
                        modifier = Modifier.weight(1f), label = { Text(tr(R.string.workspace_resolution_height)) },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done))
                }
                DisplayPreview(size ?: initial, settings.refreshHz, false)
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { size?.let(save) }) { Text(tr(R.string.text_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.text_cancel)) } },
    )
}

@Composable
private fun DisplayPreview(size: Pair<Int, Int>, refreshHz: Int, native: Boolean) {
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
                    Text(if (native) tr(R.string.text_native_resolution) else tr(R.string.text_guest_resolution),
                        style = MaterialTheme.typography.labelMedium)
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

@Composable
private fun InputSettings(settings: Settings, save: (Settings) -> Unit, keyboard: () -> Unit) {
    val count = settings.keyMap.size + settings.androidKeyMap.size
    val input = settings.desktop
    val saveInput: (local.workspace.model.DesktopPreferences) -> Unit = { save(settings.copy(desktop = it)) }
    Surface(onClick = keyboard, color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer, shape = RoundedCornerShape(24.dp)) {
        Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            SettingGlyph(SettingSection.Input, Modifier.size(34.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(tr(R.string.text_keyboard_mapping), style = MaterialTheme.typography.titleLarge)
                Text(if (count == 0) tr(R.string.text_detect_and_remap_hardware_and_volume_keys) else tr(R.string.text_1_custom_mappings, count),
                    style = MaterialTheme.typography.bodyMedium)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
    SettingsPanel(tr(R.string.text_touch_mode)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (mode in TouchMode.entries) {
                FilterChip(mode == settings.touch, onClick = { save(settings.copy(touch = mode)) },
                    label = { Text(mode.label) })
            }
        }
        Text(when (settings.touch) {
            TouchMode.Direct -> tr(R.string.text_send_multitouch_events_directly_to_the_linux_desktop)
            TouchMode.Pointer -> tr(R.string.text_touch_sets_the_pointer_position_tap_to_click_hold_to_drag_and_scr)
            TouchMode.Disabled -> tr(R.string.text_mouse_and_trackpad_input_remain_available)
            TouchMode.Trackpad -> tr(R.string.text_move_with_one_finger_scroll_with_two_and_tap_with_two_or_three_to)
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SettingsPanel(tr(R.string.text_mouse_and_stylus)) {
        ToggleRow(tr(R.string.text_invert_scrolling), "", input.invertScroll) { saveInput(input.copy(invertScroll = it)) }
        if (settings.touch == TouchMode.Pointer)
            ToggleRow(tr(R.string.text_move_pointer_on_tap), "", input.tapToMove) { saveInput(input.copy(tapToMove = it)) }
        ToggleRow(tr(R.string.text_capture_external_mouse), tr(R.string.text_click_the_desktop_to_capture_press_esc_to_release), input.pointerCapture) {
            saveInput(input.copy(pointerCapture = it))
        }
        if (input.pointerCapture) CatalogSelect(tr(R.string.text_captured_pointer_axes), input.pointerAxes, PointerAxes.entries, { it.label }) {
            saveInput(input.copy(pointerAxes = it))
        }
        if (input.pointerCapture || settings.touch == TouchMode.Trackpad)
            CatalogSelect(tr(R.string.text_pointer_speed), input.pointerSpeed, listOf(25, 50, 75, 100, 125, 150, 200, 250, 300), { "$it%" }) {
                saveInput(input.copy(pointerSpeed = it))
            }
        ToggleRow(tr(R.string.text_use_stylus_as_mouse), "", input.stylusAsMouse) { saveInput(input.copy(stylusAsMouse = it)) }
        if (input.stylusAsMouse) ToggleRow(tr(R.string.text_use_barrel_button_for_right_click), "", input.stylusBarrelClick) {
            saveInput(input.copy(stylusBarrelClick = it))
        }
    }
    SettingsPanel(tr(R.string.text_hardware_shortcuts)) {
        AccessibilityKeyboardSetting()
        ToggleRow(tr(R.string.text_prefer_scan_codes), "", input.preferScanCodes) { saveInput(input.copy(preferScanCodes = it)) }
        ToggleRow(tr(R.string.text_ignore_gamepad_buttons), "", input.ignoreGamepad) { saveInput(input.copy(ignoreGamepad = it)) }
        ToggleRow(tr(R.string.text_pause_accessibility_interception_with_esc), tr(R.string.text_tap_the_desktop_to_resume), input.pauseShortcutsWithEsc) {
            saveInput(input.copy(pauseShortcutsWithEsc = it))
        }
    }
    SettingsPanel(tr(R.string.workspace_soft_keyboard)) {
        ToggleRow(tr(R.string.workspace_back_ime), "", input.backShowsKeyboard) {
            saveInput(input.copy(backShowsKeyboard = it))
        }
        if (input.backShowsKeyboard) ToggleRow(tr(R.string.workspace_ime_with_hardware), "", input.keyboardWithHardware) {
            saveInput(input.copy(keyboardWithHardware = it))
        }
    }
    SettingsPanel(tr(R.string.text_extra_keys_bar)) {
        ToggleRow(tr(R.string.workspace_extra_keys_enabled), "", input.toolbarEnabled) { saveInput(input.copy(toolbarEnabled = it)) }
        if (input.toolbarEnabled) {
            ToggleRow(tr(R.string.text_show_at_startup), "", input.toolbarInitiallyVisible) { saveInput(input.copy(toolbarInitiallyVisible = it)) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CatalogSelect(tr(R.string.text_position), input.toolbarEdge, ToolbarEdge.entries, { it.label }) { saveInput(input.copy(toolbarEdge = it)) }
                CatalogSelect(tr(R.string.text_opacity), input.toolbarOpacity, listOf(25, 50, 75, 100), { "$it%" }) {
                    saveInput(input.copy(toolbarOpacity = it))
                }
            }
        }
    }
}

@Composable
private fun AccessibilityKeyboardSetting() {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    fun enabled(): Boolean = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any {
        it.resolveInfo.serviceInfo.packageName == context.packageName &&
            it.resolveInfo.serviceInfo.name == DesktopKeyService::class.java.name
    }
    var granted by remember(manager) { mutableStateOf(enabled()) }
    DisposableEffect(manager) {
        val observer = AccessibilityManager.AccessibilityServicesStateChangeListener { granted = enabled() }
        manager.addAccessibilityServicesStateChangeListener(context.mainExecutor, observer)
        onDispose { manager.removeAccessibilityServicesStateChangeListener(observer) }
    }
    SettingAction(if (granted) tr(R.string.text_accessibility_keyboard_forwarding_enabled) else tr(R.string.text_configure_accessibility_keyboard_forwarding),
        tr(R.string.text_forward_hardware_keys_while_the_desktop_or_keyboard_editor_has_fo)) {
        context.startActivity(Intent(ACTION_ACCESSIBILITY_SETTINGS))
    }
}

private enum class LinuxDialog { Niri, Driver, Environment }

@Composable
private fun LinuxSettings(settings: Settings, runtime: RuntimeMode, chrootOnly: Boolean, save: (Settings) -> Unit) {
    var dialogue by remember { mutableStateOf<LinuxDialog?>(null) }
    SettingsPanel(tr(R.string.text_container_runtime)) {
        if (chrootOnly) Text(RuntimeMode.Chroot.label)
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (mode in RuntimeMode.entries) {
                FilterChip(mode == settings.runtime, onClick = { save(settings.copy(runtime = mode)) },
                    label = { Text(mode.label) })
            }
        }
        Text(when (runtime) {
            RuntimeMode.Auto -> tr(R.string.text_starts_with_chroot_and_falls_back_to_proot)
            RuntimeMode.Chroot -> tr(R.string.text_starts_an_isolated_mount_namespace_with_authorized_root)
            RuntimeMode.PRoot -> tr(R.string.text_runs_with_the_android_app_s_credentials)
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SettingsPanel(tr(R.string.linux_desktop_settings)) {
        SettingAction(tr(R.string.text_niri_executable_and_configuration), if (settings.niriConfig.isEmpty()) tr(R.string.text_use_built_in_kdl) else settings.niriConfig,
            onClick = { dialogue = LinuxDialog.Niri })
        ToggleRow(tr(R.string.text_start_noctalia), tr(R.string.text_with_the_built_in_niri_configuration), settings.startNoctalia) {
            save(settings.copy(startNoctalia = it))
        }
        SettingAction(tr(R.string.text_environment_variables), tr(R.string.text_1_custom_variables, settings.guestEnvironment.size),
            onClick = { dialogue = LinuxDialog.Environment })
    }
    SettingsPanel(tr(R.string.text_graphics_driver)) {
        SettingAction(tr(R.string.text_mesa_driver_file), settings.panvkIcd.ifEmpty { tr(R.string.text_use_software_rendering) },
            onClick = { dialogue = LinuxDialog.Driver })
        val ahbAvailable = runtime != RuntimeMode.PRoot && settings.mesaPackage.isEmpty() &&
            settings.panvkIcd.isNotEmpty() && settings.display != DisplayPath.Headless
        if (ahbAvailable) ToggleRow(tr(R.string.text_direct_ahb_output), tr(R.string.text_enable_for_compatible_panvk_wsi_swapchains), settings.desktopAhb) {
            save(settings.copy(desktopAhb = it))
        }
        ToggleRow(tr(R.string.text_asynchronous_acquire_fences), tr(R.string.text_submit_frames_asynchronously_when_supported_by_the_driver), settings.acquireFence) {
            save(settings.copy(acquireFence = it))
        }
        if (ahbAvailable && settings.desktopAhb) ToggleRow(tr(R.string.text_nested_dma_heap), tr(R.string.text_allow_the_nested_compositor_to_use_the_specified_allocator), settings.nestedDmaHeap) {
            save(settings.copy(nestedDmaHeap = it))
        }
    }
    when (dialogue) {
        LinuxDialog.Niri -> EditDialog(tr(R.string.text_niri_executable_and_configuration), listOf(
            EditField(tr(R.string.text_guest_home_directory), settings.guestHome),
            EditField(tr(R.string.text_niri_executable), settings.niriProgram),
            EditField("Niri KDL", settings.niriConfig, tr(R.string.text_leave_blank_to_use_the_built_in_configuration)),
        ), { dialogue = null }) { (home, program, config) ->
            settings.copy(guestHome = home.trim(), niriProgram = program.trim(), niriConfig = config.trim()).validate().also(save)
        }
        LinuxDialog.Driver -> EditDialog(tr(R.string.text_mesa_driver_file), listOf(
            EditField(tr(R.string.text_panvk_icd_file), settings.panvkIcd, tr(R.string.text_absolute_guest_path_leave_blank_for_software_rendering)),
            EditField(tr(R.string.text_mesa_egl_vendor_file), settings.mesaEglVendor, tr(R.string.text_optional_absolute_guest_path)),
        ), { dialogue = null }) { (icd, egl) ->
            settings.copy(panvkIcd = icd.trim(), mesaEglVendor = egl.trim()).validate().also(save)
        }
        LinuxDialog.Environment -> EditDialog(tr(R.string.text_guest_environment_variables), listOf(EditField(tr(R.string.text_environment_variables),
            settings.guestEnvironment.entries.joinToString("\n") { "${it.key}=${it.value}" },
            tr(R.string.text_one_name_value_per_line), multiline = true)), { dialogue = null }) { (text) ->
            val variables = text.lineSequence().filter(String::isNotBlank).associate { line ->
                val sides = line.split('=', limit = 2)
                require(sides.size == 2) { tr(R.string.text_each_line_must_contain_a_variable_name_and_an_equals_sign) }
                sides[0].trim() to sides[1]
            }
            settings.copy(guestEnvironment = variables).validate().also(save)
        }
        null -> Unit
    }
}

@Composable
private fun DiagnosticSettings(settings: Settings, save: (Settings) -> Unit, debug: () -> Unit) {
    val context = LocalContext.current
    SettingsPanel(tr(R.string.workspace_language)) {
        TextButton(onClick = {
            context.startActivity(Intent(ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        }) { Text(tr(R.string.workspace_language)) }
    }
    var advanced by remember { mutableStateOf(false) }
    SettingsPanel(tr(R.string.text_display_diagnostics)) {
        Text(tr(R.string.text_backend), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (item in DisplayPath.entries) {
                FilterChip(item == settings.display, onClick = { save(settings.copy(display = item)) },
                    label = { Text(item.label) })
            }
        }
        SettingAction(tr(R.string.text_probe_duration_and_logs), tr(R.string.text_1_s, settings.benchmarkSeconds) +
            if (settings.statisticsSeconds == 0) tr(R.string.text_frame_statistics_off) else tr(R.string.text_log_every_1_seconds, settings.statisticsSeconds),
            onClick = { advanced = true })
        SettingAction(tr(R.string.text_open_debug_workspace), tr(R.string.text_run_probes_and_manage_configurations), onClick = debug)
    }
    if (advanced) EditDialog(tr(R.string.text_probe_duration_and_logs), listOf(
        EditField(tr(R.string.text_probe_duration_seconds), settings.benchmarkSeconds.toString(), numeric = true),
        EditField(tr(R.string.text_frame_statistics_interval_seconds), settings.statisticsSeconds.toString(), tr(R.string.text_0_disables), numeric = true),
    ), { advanced = false }) { (seconds, interval) ->
        settings.copy(benchmarkSeconds = seconds.toInt(), statisticsSeconds = interval.toInt()).validate().also(save)
    }
}

internal data class EditField(val label: String, val initial: String, val hint: String? = null,
    val numeric: Boolean = false, val multiline: Boolean = false)

@Composable
internal fun EditDialog(title: String, fields: List<EditField>, close: () -> Unit,
    confirmLabel: String = tr(R.string.text_save), submit: (List<String>) -> Unit) {
    val values = remember(fields) { mutableStateListOf<String>().apply { addAll(fields.map(EditField::initial)) } }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((index, field) in fields.withIndex()) {
                    OutlinedTextField(values[index], { values[index] = it; error = null }, Modifier.fillMaxWidth(),
                        label = { Text(field.label) },
                        supportingText = field.hint?.let { hint -> { Text(hint) } },
                        keyboardOptions = if (field.numeric) KeyboardOptions(keyboardType = KeyboardType.Number)
                            else KeyboardOptions.Default,
                        singleLine = !field.multiline, minLines = if (field.multiline) 4 else 1, maxLines = if (field.multiline) 8 else 1)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                runCatching { submit(values.toList()) }.onSuccess { close() }.onFailure {
                    error = if (it is NumberFormatException) tr(R.string.text_enter_a_valid_number) else it.localizedMessage ?: tr(R.string.text_check_the_configuration)
                }
            }) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.text_cancel)) } },
    )
}

@Composable
internal fun SettingsPanel(title: String, action: (@Composable () -> Unit)? = null,
                           content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (action == null) Text(title, style = MaterialTheme.typography.titleLarge)
            else Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                action()
            }
            content()
        }
    }
}

@Composable
internal fun SettingAction(title: String, detail: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier.fillMaxWidth(), color = Color.Transparent,
        shape = RoundedCornerShape(11.dp)) {
        Row(Modifier.heightIn(min = 52.dp).padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, Modifier.size(19.dp))
        }
    }
}

@Composable
internal fun ToggleRow(title: String, detail: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (detail.isNotEmpty())
                Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Switch(value, onChange)
    }
}

@Composable
internal fun SettingGlyph(section: SettingSection, modifier: Modifier) {
    val color = androidx.compose.material3.LocalContentColor.current
    Canvas(modifier) {
        val unit = size.minDimension / 24
        fun line(x1: Int, y1: Int, x2: Int, y2: Int) {
            drawLine(color, Offset(x1 * unit, y1 * unit), Offset(x2 * unit, y2 * unit), 1.65f * unit, StrokeCap.Round)
        }
        fun outline(x: Int, y: Int, w: Int, h: Int, corners: Float = 2.5f) {
            drawRoundRect(color, Offset(x * unit, y * unit), Size(w * unit, h * unit),
                CornerRadius(corners * unit), style = Stroke(1.65f * unit))
        }
        when (section) {
            SettingSection.Display -> {
                outline(2, 3, 20, 14)
                line(12, 17, 12, 21)
                line(8, 21, 16, 21)
            }
            SettingSection.Input -> {
                outline(2, 5, 20, 14)
                for (x in listOf(6, 10, 14, 18)) {
                    drawCircle(color, .75f * unit, Offset(x * unit, 9 * unit))
                    drawCircle(color, .75f * unit, Offset(x * unit, 12 * unit))
                }
                line(8, 15, 16, 15)
            }
            SettingSection.Linux -> {
                outline(2, 4, 20, 16)
                line(6, 8, 10, 12)
                line(10, 12, 6, 16)
                line(13, 16, 18, 16)
            }
            SettingSection.Drivers -> {
                outline(4, 4, 16, 16)
                outline(8, 8, 8, 8, 1f)
                for (position in 8..16 step 4) {
                    line(2, position, 4, position)
                    line(20, position, 22, position)
                    line(position, 2, position, 4)
                    line(position, 20, position, 22)
                }
            }
            SettingSection.Devices -> {
                outline(6, 3, 12, 18)
                line(9, 8, 15, 8)
                line(9, 12, 15, 12)
                line(11, 17, 13, 17)
            }
            SettingSection.Diagnostics -> {
                line(2, 14, 6, 14)
                line(6, 14, 9, 6)
                line(9, 6, 13, 18)
                line(13, 18, 17, 11)
                line(17, 11, 22, 11)
            }
        }
    }
}
