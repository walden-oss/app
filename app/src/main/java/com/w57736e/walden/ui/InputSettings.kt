package com.w57736e.walden.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.input.DesktopKeyService
import com.w57736e.walden.model.DesktopBackAction
import com.w57736e.walden.model.PointerAxes
import com.w57736e.walden.model.Settings
import com.w57736e.walden.model.TouchMode
import com.w57736e.walden.tr

@Composable
internal fun InputSettings(settings: Settings, save: (Settings) -> Unit, global: Boolean,
    keyboard: () -> Unit, terminalShortcuts: () -> Unit, desktopControls: () -> Unit) {
    val count = settings.keyMap.size + settings.androidKeyMap.size
    val input = settings.desktop
    val saveInput: (com.w57736e.walden.model.DesktopPreferences) -> Unit = { save(settings.copy(desktop = it)) }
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
    if (global) SettingsPanel(tr(R.string.terminal_shortcuts_section)) {
        SettingAction(tr(R.string.terminal_shortcuts_title), tr(R.string.terminal_shortcuts_summary), onClick = terminalShortcuts)
    }
    SettingsPanel(tr(R.string.text_touch_mode)) {
        TouchChoices(settings.touch, { save(settings.copy(touch = it)) })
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
        if (global) AccessibilityKeyboardSetting()
        ToggleRow(tr(R.string.text_prefer_scan_codes), "", input.preferScanCodes) { saveInput(input.copy(preferScanCodes = it)) }
        ToggleRow(tr(R.string.text_ignore_gamepad_buttons), "", input.ignoreGamepad) { saveInput(input.copy(ignoreGamepad = it)) }
        ToggleRow(tr(R.string.text_pause_accessibility_interception_with_esc), tr(R.string.text_tap_the_desktop_to_resume), input.pauseShortcutsWithEsc) {
            saveInput(input.copy(pauseShortcutsWithEsc = it))
        }
    }
    SettingsPanel(tr(R.string.workspace_soft_keyboard)) {
        CatalogSelect(tr(R.string.desktop_back_action), input.backAction, DesktopBackAction.entries,
            { it.label }) { saveInput(input.copy(backAction = it)) }
        CatalogSelect(tr(R.string.desktop_back_interval), input.doubleBackMillis, listOf(250, 350, 500, 750),
            { tr(R.string.desktop_back_millis, it) }) { saveInput(input.copy(doubleBackMillis = it)) }
        if (input.backAction == DesktopBackAction.Keyboard) {
            ToggleRow(tr(R.string.workspace_ime_with_hardware), "", input.keyboardWithHardware) {
                saveInput(input.copy(keyboardWithHardware = it))
            }
        }
    }
    SettingsPanel(tr(R.string.desktop_controls)) {
        if (global) {
            SettingAction(tr(R.string.desktop_overlay_settings), tr(R.string.desktop_overlay_settings_summary), onClick = desktopControls)
        } else {
            DesktopControlVisibility(input, saveInput)
            ToggleRow(tr(R.string.text_extra_keys), "", input.toolbarEnabled) { saveInput(input.copy(toolbarEnabled = it)) }
            ToggleRow(tr(R.string.desktop_remember_overlays), "", input.rememberOverlays) {
                saveInput(input.copy(rememberOverlays = it))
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
