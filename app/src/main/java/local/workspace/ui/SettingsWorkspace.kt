package local.workspace.ui

import local.workspace.R
import local.workspace.tr

import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.display.DesktopGeometry
import local.workspace.display.desktopGeometry
import local.workspace.display.followsWindow
import local.workspace.display.dimensionLabel
import local.workspace.model.DisplayPath
import local.workspace.model.DmaHeapAccess
import local.workspace.model.DesktopBackAction
import local.workspace.model.Distribution
import local.workspace.model.RuntimeMode
import local.workspace.model.Settings
import local.workspace.model.TouchMode
import local.workspace.model.DesktopOrientation
import local.workspace.model.DesktopPresentation
import local.workspace.model.PointerAxes
import local.workspace.model.StatisticsPreferences
import local.workspace.model.defaultDesktopShortcuts
import local.workspace.input.DesktopKeyService

@Serializable
internal enum class SettingSection(private val titleId: Int, private val summaryId: Int) {
    Display(R.string.text_display_and_rendering, R.string.text_resolution_refresh_rate_and_buffers),
    Input(R.string.text_keyboard_and_touch, R.string.text_key_mapping_and_touch_input),
    Linux(R.string.text_linux_session, R.string.text_runtime_niri_and_drivers),
    Devices(R.string.text_device_bridge, R.string.text_android_status_audio_and_camera),
    Appearance(R.string.appearance_settings, R.string.appearance_summary),
    About(R.string.about_title, R.string.about_summary);

    val title get() = tr(titleId)
    val summary get() = tr(summaryId)
}

@Serializable
internal enum class SettingDetail(private val titleId: Int) {
    Keyboard(R.string.text_keyboard_mapping),
    TerminalShortcuts(R.string.terminal_shortcuts_title),
    DesktopControls(R.string.desktop_overlay_settings),
    DesktopShortcuts(R.string.desktop_configure_shortcuts),
    Mesa(R.string.text_mesa_driver_file),
    Configuration(R.string.container_config_title);

    val title get() = tr(titleId)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SettingsWorkspace(
    state: WorkspaceState,
    controller: WorkspaceController,
    distribution: Distribution?,
    section: SettingSection?,
    detail: SettingDetail?,
    twoPane: Boolean,
    homeViewportHeight: Dp,
    onSection: (SettingSection) -> Unit,
    onDetail: (SettingDetail) -> Unit,
) {
    val settings = remember(distribution, state.settingsRevision, state.defaults) {
        distribution?.let(controller::settingsFor) ?: state.defaults
    }
    val save: (Settings) -> Unit = { controller.save(it, announce = false, distribution = distribution) }
    val runtime = distribution?.runtime(settings.runtime) ?: settings.runtime
    val sections = SettingSection.entries.filter {
        distribution == null || it != SettingSection.Appearance && it != SettingSection.About
    }
    val active = section?.takeIf(sections::contains) ?: if (twoPane) sections.first() else null
    val inset = if (twoPane) 24.dp else 16.dp
    val stateHolder = rememberSaveableStateHolder()
    val motion = MaterialTheme.motionScheme
    val end = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val form: @Composable (SettingSection?) -> Unit = { scope ->
        val key = detail?.name ?: scope?.name ?: "overview"
        stateHolder.SaveableStateProvider(key) {
            LazyColumn(Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 20.dp)) {
                item {
                    CompositionLocalProvider(LocalSettingsSwitchIcons provides (distribution == null)) {
                        when {
                            detail == SettingDetail.Keyboard -> KeyboardEditor(settings, save)
                            detail == SettingDetail.TerminalShortcuts -> TerminalShortcutEditor(state.appearance.terminalShortcuts) {
                                controller.saveAppearance(state.appearance.copy(terminalShortcuts = it))
                            }
                            detail == SettingDetail.DesktopControls ->
                                DesktopOverlaySettings(controller, state.appearance.desktopOverlays, state.appearance.terminalShortcuts,
                                    settings.desktop, { save(settings.copy(desktop = it)) },
                                    { onDetail(SettingDetail.DesktopShortcuts) }, { onDetail(SettingDetail.TerminalShortcuts) })
                            detail == SettingDetail.DesktopShortcuts ->
                                TerminalShortcutEditor(state.appearance.desktopOverlays.shortcuts, defaultDesktopShortcuts, terminal = false) {
                                    val appearance = controller.state.value.appearance
                                    controller.saveAppearance(appearance.copy(desktopOverlays = appearance.desktopOverlays.copy(shortcuts = it)))
                                }
                            detail == SettingDetail.Mesa -> DriverSettings(state, controller, settings, distribution, save)
                            detail == SettingDetail.Configuration && distribution != null -> ContainerConfigurationEditor(distribution, state, controller)
                            scope != null -> SettingsDetail(state, controller, settings, runtime, distribution, scope,
                                homeViewportHeight, save, onDetail)
                            else -> SectionMenu(sections, null, onSection, Modifier.fillMaxWidth())
                        }
                    }
                    if (distribution != null && detail == null &&
                        (scope == null || scope == SettingSection.Linux)) {
                        FlowRow(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (distribution.external == null) ContainerReset(distribution, state, controller)
                            ContainerDeleteButton(distribution, state, controller)
                        }
                    }
                }
            }
        }
    }
    Row(Modifier.width(if (detail == SettingDetail.Keyboard) 1350.dp else 1130.dp)
        .fillMaxSize().padding(start = inset, end = inset, top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Top) {
        if (twoPane && detail != SettingDetail.Keyboard) {
            SectionMenu(sections, active, onSection, Modifier.width(220.dp).verticalScroll(rememberScrollState()))
        }
        if (twoPane && detail == null) {
            AnimatedContent(active, Modifier.weight(1f).fillMaxHeight().clipToBounds(), transitionSpec = {
                val direction = if ((targetState?.ordinal ?: 0) >= (initialState?.ordinal ?: 0)) end else -end
                workspacePageMotion(motion, direction, travel = .08f)
            }, label = "Settings scope", content = { form(it) })
        } else {
            Box(Modifier.weight(1f)) { form(active) }
        }
    }
}

@Composable
internal fun ContainerSettingsResetAction(distribution: Distribution, state: WorkspaceState, controller: WorkspaceController) {
    val resettable = remember(distribution, state.settingsRevision) { controller.hasOverrides(distribution) }
    if (!resettable) return
    var reset by rememberSaveable(distribution.id) { mutableStateOf(false) }
    TextButton(onClick = { reset = true }) { Text(tr(R.string.reset_container_settings)) }
    if (reset) AlertDialog(
        onDismissRequest = { reset = false },
        title = { Text(tr(R.string.reset_container_settings)) },
        text = { Text(tr(R.string.reset_container_settings_prompt)) },
        confirmButton = { TextButton(onClick = {
            controller.resetContainerSettings(distribution)
            reset = false
        }) { Text(tr(R.string.reset_container_settings)) } },
        dismissButton = { TextButton(onClick = { reset = false }) { Text(tr(R.string.text_cancel)) } },
    )
}

@Composable
private fun ContainerReset(distribution: Distribution, state: WorkspaceState, controller: WorkspaceController) {
    var confirm by rememberSaveable(distribution.id) { mutableStateOf(false) }
    val needsArchive = distribution.image == null && distribution.configuration.recipe?.rootfs == null
    val pickArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.resetContainer(distribution, uri)
    }
    val pending = state.rootfs.install
    val resettingThis = pending?.targetId == distribution.id
    FilledTonalButton(
        onClick = { if (resettingThis) controller.showRootfsInstall() else confirm = true },
        enabled = resettingThis || (pending == null && !state.importing && !state.running),
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer),
    ) { Text(tr(R.string.workspace_reset_title)) }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(tr(R.string.workspace_reset_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(tr(if (distribution.configuration.recipe != null) R.string.workspace_reset_recipe_prompt else
                    R.string.workspace_reset_rootfs_prompt, distribution.name))
                if (needsArchive) Text(tr(R.string.workspace_reset_choose_archive))
            }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(tr(R.string.text_cancel)) } },
        confirmButton = {
            Button(onClick = {
                confirm = false
                if (needsArchive) pickArchive.launch(arrayOf("*/*")) else controller.resetContainer(distribution)
            }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError)) {
                Text(tr(if (needsArchive) R.string.text_choose_file else R.string.workspace_reset_title))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SectionMenu(sections: List<SettingSection>, selected: SettingSection?, select: (SettingSection) -> Unit, modifier: Modifier) {
    val anchors = remember(sections) { SelectionAnchors() }
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val corner = 17.dp
    Box(modifier.then(anchors.group())) {
        SlidingSelection(anchors, sections.indexOf(selected), sections.size, colors.primaryContainer,
            corner, itemColor = colors.surfaceContainerLow)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((index, section) in sections.withIndex()) {
                val active = selected == section
                val contentColor by animateColorAsState(
                    if (active) colors.onPrimaryContainer else colors.onSurface,
                    motion.fastEffectsSpec(), label = "Scope content")
                val arrow by animateFloatAsState(if (active) 0f else 1f, motion.fastEffectsSpec(), label = "Scope arrow")
                Surface(onClick = { select(section) }, modifier = Modifier.fillMaxWidth().then(anchors.item(index))
                    .semantics { this.selected = active }, shape = RoundedCornerShape(corner),
                    color = Color.Transparent, contentColor = contentColor) {
                    Row(Modifier.fillMaxWidth().padding(start = 13.dp, top = 13.dp, end = 8.dp, bottom = 13.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        SettingGlyph(section, Modifier.size(23.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(section.title, style = MaterialTheme.typography.titleSmall)
                            Text(section.summary, style = MaterialTheme.typography.labelSmall)
                        }
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                            Modifier.size(16.dp).alpha(arrow))
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsDetail(
    state: WorkspaceState, controller: WorkspaceController, settings: Settings, runtime: RuntimeMode,
    distribution: Distribution?, section: SettingSection, homeViewportHeight: Dp, save: (Settings) -> Unit,
    onDetail: (SettingDetail) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        when (section) {
            SettingSection.Display -> DisplaySettings(settings, save)
            SettingSection.Input -> InputSettings(settings, save, distribution == null,
                keyboard = { onDetail(SettingDetail.Keyboard) },
                terminalShortcuts = { onDetail(SettingDetail.TerminalShortcuts) },
                desktopControls = { onDetail(SettingDetail.DesktopControls) })
            SettingSection.Linux -> {
                val driver = state.drivers.installed.firstOrNull {
                    it.id == settings.mesaPackage && (distribution != null || !it.distributionSpecific)
                }
                LinuxSettings(settings, runtime, distribution, controller, driver?.label,
                    driver?.presentation?.ahb ?: settings.panvkIcd.isNotEmpty(),
                    driver?.presentation?.nestedHeap ?: settings.panvkIcd.isNotEmpty(), save,
                    editConfiguration = { onDetail(SettingDetail.Configuration) }, openDrivers = { onDetail(SettingDetail.Mesa) })
                if (distribution != null) LinuxRuntimePackages(state, controller, distribution)
                if (distribution == null) {
                    PRootSettings(state.prootBinaries, controller)
                    QemuSettings(state.qemu, controller)
                }
            }
            SettingSection.Devices -> DeviceSettings(settings.devices, state.shizuku, state.shizukuAuthorized,
                controller.usb, controller::shizuku, runtime, distribution == null) {
                save(settings.copy(devices = it))
            }
            SettingSection.Appearance -> AppearanceSettings(state, controller, homeViewportHeight)
            SettingSection.About -> AboutWorkspace(controller.appUpdates, controller::message)
        }
    }
}

@Composable
private fun DisplaySettings(settings: Settings, save: (Settings) -> Unit) {
    val supportsPip = LocalContext.current.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    var dialogue by rememberSaveable { mutableStateOf<DisplayDialog?>(null) }
    val geometry = desktopGeometry(settings)
    val presets = (listOf(100, 90, 80, 75, 67, 60, 50, 40, 33) + settings.desktop.renderScale)
        .distinct().sortedBy { if (it == 100) Int.MIN_VALUE else -it }.distinctBy(geometry::scaled)
    SettingsPanel(tr(R.string.text_desktop_output)) {
        val resolutionLabel = when {
            settings.followsWindow -> R.string.desktop_window_resolution
            settings.dimensions == null && settings.desktop.renderScale == 100 -> R.string.text_native_resolution
            else -> R.string.text_guest_resolution
        }
        DisplayPreview(geometry.resolve(settings), settings.refreshHz, tr(resolutionLabel))
        Text(tr(R.string.text_guest_resolution), style = MaterialTheme.typography.titleSmall)
        if (settings.display != DisplayPath.Headless) {
            ToggleRow(tr(R.string.desktop_follow_window), "", settings.followsWindow) {
                save(settings.copy(desktop = settings.desktop.copy(followWindow = it)))
            }
        }
        if (!settings.followsWindow) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (percent in presets) {
                val selected = settings.dimensions == null && geometry.scaled(percent) == geometry.resolve(settings)
                FilterChip(selected, onClick = { save(settings.copy(resolution = "native",
                    desktop = settings.desktop.copy(renderScale = percent, followWindow = false))) }, label = {
                    Text(if (percent == 100) tr(R.string.desktop_device_native) else geometry.scaled(percent).dimensionLabel())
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
        ToggleRow(tr(R.string.text_headless), "", settings.display == DisplayPath.Headless) {
            save(settings.copy(display = if (it) DisplayPath.Headless else DisplayPath.DirectSurface))
        }
        if (settings.resolution == "native" && !settings.followsWindow) CatalogSelect(tr(R.string.workspace_render_scale), settings.desktop.renderScale,
            listOf(30, 50, 75, 100, 125, 150, 200, 250, 300), { "$it%" }) {
            save(settings.copy(desktop = settings.desktop.copy(renderScale = it)))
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
        ChoiceGroup(DesktopOrientation.entries, settings.desktop.orientation, {
            save(settings.copy(desktop = settings.desktop.copy(orientation = it)))
        }) { orientation ->
            val glyph = when (orientation) {
                DesktopOrientation.Auto -> R.drawable.ic_orientation_auto
                DesktopOrientation.Landscape -> R.drawable.ic_orientation_landscape
                DesktopOrientation.Portrait -> R.drawable.ic_orientation_portrait
            }
            Icon(painterResource(glyph), orientation.label, Modifier.size(22.dp))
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

@Composable
private fun InputSettings(settings: Settings, save: (Settings) -> Unit, global: Boolean,
    keyboard: () -> Unit, terminalShortcuts: () -> Unit, desktopControls: () -> Unit) {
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
    if (global) SettingsPanel(tr(R.string.terminal_shortcuts_section)) {
        SettingAction(tr(R.string.terminal_shortcuts_title), tr(R.string.terminal_shortcuts_summary), onClick = terminalShortcuts)
    }
    SettingsPanel(tr(R.string.text_touch_mode)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val choose: (TouchMode) -> Unit = { save(settings.copy(touch = it)) }
            if (maxWidth < 420.dp) {
                CatalogSelect("", settings.touch, TouchMode.entries, { it.label }, choose)
            } else {
                ChoiceGroup(TouchMode.entries, settings.touch, choose) { Text(it.label) }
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

private enum class LinuxDialog { Environment, Username }

@Composable
private fun LinuxSettings(settings: Settings, runtime: RuntimeMode, distribution: Distribution?,
                          controller: WorkspaceController, driverLabel: String?, driverAhb: Boolean,
                          driverNestedHeap: Boolean, save: (Settings) -> Unit,
                          editConfiguration: () -> Unit, openDrivers: () -> Unit) {
    var dialogue by rememberSaveable { mutableStateOf<LinuxDialog?>(null) }
    SettingsPanel(tr(R.string.text_container_runtime)) {
        if (distribution?.chrootOnly == true || distribution?.prootOnly == true) {
            Text(runtime.label, style = MaterialTheme.typography.titleMedium)
            Text(if (distribution.architecture?.emulator != null) tr(R.string.qemu_builtin_required) else runtime.detail(),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (distribution != null) {
            RuntimePicker(distribution.runtimePin, inherited = runtime, label = "",
                useGlobal = { controller.pinRuntime(distribution, null) }) { controller.pinRuntime(distribution, it) }
        } else {
            RuntimePicker(runtime, label = "") { save(settings.copy(runtime = it)) }
        }
        if (runtime == RuntimeMode.Auto || runtime == RuntimeMode.PRoot) {
            ToggleRow(tr(R.string.proot_redirect_ports), tr(R.string.proot_redirect_ports_detail),
                settings.redirectPrivilegedPorts) { save(settings.copy(redirectPrivilegedPorts = it)) }
        }
    }
    if (RuntimeMode.Chroot.available && (distribution == null || !runtime.rootless)) {
        val devices = settings.chrootDevices
        SettingsPanel(tr(R.string.chroot_device_allowlist)) {
            ToggleRow(tr(R.string.chroot_gpu_device), tr(R.string.chroot_gpu_device_detail), devices.gpu) {
                save(settings.copy(chrootDevices = devices.copy(gpu = it)))
            }
            Text(tr(R.string.chroot_dma_heap), style = MaterialTheme.typography.titleSmall)
            ChoiceGroup(DmaHeapAccess.entries, devices.dmaHeap, { save(settings.copy(chrootDevices = devices.copy(dmaHeap = it))) }) {
                Text(tr(when (it) {
                    DmaHeapAccess.Auto -> R.string.chroot_dma_heap_auto
                    DmaHeapAccess.Enabled -> R.string.chroot_dma_heap_enabled
                    DmaHeapAccess.Disabled -> R.string.text_off
                }))
            }
            Text(tr(when (devices.dmaHeap) {
                DmaHeapAccess.Auto -> R.string.chroot_dma_heap_auto_detail
                DmaHeapAccess.Enabled -> R.string.chroot_dma_heap_enabled_detail
                DmaHeapAccess.Disabled -> R.string.chroot_dma_heap_disabled_detail
            }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (devices.dmaHeap != DmaHeapAccess.Disabled) {
                ToggleRow(tr(R.string.chroot_uncached_heap), tr(R.string.chroot_uncached_heap_detail), devices.uncachedDmaHeap) {
                    save(settings.copy(chrootDevices = devices.copy(uncachedDmaHeap = it)))
                }
            }
        }
    }
    SettingsPanel(tr(R.string.guest_user_session)) {
        when {
            distribution?.external != null -> Text(distribution.external.user, style = MaterialTheme.typography.titleMedium)
            distribution?.guestUsername == "" -> Text(tr(R.string.guest_install_account_off),
                style = MaterialTheme.typography.bodyMedium)
            else -> SettingAction(tr(R.string.text_linux_username),
                settings.guestUsername.ifEmpty { distribution?.guestUsername ?: tr(R.string.guest_use_container_account) },
                onClick = { dialogue = LinuxDialog.Username })
        }
    }
    SettingsPanel(tr(R.string.linux_desktop_settings)) {
        if (distribution != null) SettingAction(tr(R.string.container_config_title),
            tr(R.string.container_config_summary), onClick = editConfiguration)
        DesktopEnvironmentRow(settings) { dialogue = LinuxDialog.Environment }
    }
    SettingsPanel(tr(R.string.text_graphics_driver)) {
        SettingAction(tr(R.string.text_mesa_driver_file), driverLabel
            ?: settings.panvkIcd.ifEmpty { tr(R.string.text_existing_guest_driver) }, onClick = openDrivers)
        val ahbAvailable = !runtime.rootless && driverAhb && settings.display != DisplayPath.Headless
        if (ahbAvailable) ToggleRow(tr(R.string.text_direct_ahb_output), tr(R.string.text_enable_for_compatible_panvk_wsi_swapchains), settings.desktopAhb) {
            save(settings.copy(desktopAhb = it))
        }
        ToggleRow(tr(R.string.text_asynchronous_acquire_fences), tr(R.string.text_submit_frames_asynchronously_when_supported_by_the_driver), settings.acquireFence) {
            save(settings.copy(acquireFence = it))
        }
        if (ahbAvailable && settings.desktopAhb && driverNestedHeap && settings.chrootDevices.gpu &&
            settings.chrootDevices.dmaHeap != DmaHeapAccess.Disabled) ToggleRow(tr(R.string.text_nested_dma_heap), tr(R.string.text_allow_the_nested_compositor_to_use_the_specified_allocator), settings.nestedDmaHeap) {
            save(settings.copy(nestedDmaHeap = it))
        }
    }
    if (settings.display != DisplayPath.Headless) {
        val tuning = settings.graphicsTuning
        SettingsPanel(tr(R.string.graphics_tuning)) {
            ToggleRow(tr(R.string.graphics_dmabuf), tr(R.string.graphics_dmabuf_detail), tuning.vulkanDmaBuf) {
                save(settings.copy(graphicsTuning = tuning.copy(vulkanDmaBuf = it)))
            }
            ExpandableSettings(tuning.vulkanDmaBuf) {
                ToggleRow(tr(R.string.graphics_implicit_linear), tr(R.string.graphics_implicit_linear_detail),
                    tuning.implicitLinearDmaBuf) {
                    save(settings.copy(graphicsTuning = tuning.copy(implicitLinearDmaBuf = it)))
                }
            }
            ToggleRow(tr(R.string.graphics_frame_timeline), tr(R.string.graphics_frame_timeline_detail), tuning.frameTimeline) {
                save(settings.copy(graphicsTuning = tuning.copy(frameTimeline = it)))
            }
            ToggleRow(tr(R.string.graphics_pace_vulkan), tr(R.string.graphics_pace_vulkan_detail), tuning.paceVulkan) {
                save(settings.copy(graphicsTuning = tuning.copy(paceVulkan = it)))
            }
            ToggleRow(tr(R.string.graphics_faster_shm), tr(R.string.graphics_faster_shm_detail), tuning.fasterShm) {
                save(settings.copy(graphicsTuning = tuning.copy(fasterShm = it)))
            }
        }
    }
    when (dialogue) {
        LinuxDialog.Username -> GuestUsernameDialog(settings.guestUsername, close = { dialogue = null }) { name ->
            save(settings.copy(guestUsername = name))
        }
        LinuxDialog.Environment -> EditDialog(tr(R.string.desktop_environment_overrides), listOf(EditField(tr(R.string.text_environment_variables),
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
private fun DesktopEnvironmentRow(settings: Settings, onClick: () -> Unit) {
    SettingAction(tr(R.string.desktop_environment_overrides), tr(R.string.text_1_custom_variables, settings.guestEnvironment.size),
        onClick = onClick)
}

internal data class EditField(val label: String, val initial: String, val hint: String? = null,
    val numeric: Boolean = false, val multiline: Boolean = false, val linkedAccount: Boolean = false)

@Composable
internal fun EditDialog(title: String, fields: List<EditField>, close: () -> Unit,
    confirmLabel: String = tr(R.string.text_save), leadingContent: (@Composable ColumnScope.() -> Unit)? = null,
    submit: (List<String>) -> Unit) {
    val values = remember(fields) { mutableStateListOf<String>().apply { addAll(fields.map(EditField::initial)) } }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                leadingContent?.invoke(this)
                for ((index, field) in fields.withIndex()) {
                    val edit: (String) -> Unit = { values[index] = it; error = null }
                    if (field.linkedAccount) GuestUsernameField(values[index], edit, field.hint, existingAccount = true)
                    else SettingsField(values[index], edit, Modifier.fillMaxWidth(),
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
internal fun SettingAction(title: String, detail: String, modifier: Modifier = Modifier, badge: String? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier.fillMaxWidth(), color = Color.Transparent,
        shape = RoundedCornerShape(11.dp)) {
        Row(Modifier.heightIn(min = 52.dp).padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            badge?.let { MetadataBadge(it) }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, Modifier.size(19.dp))
        }
    }
}

private val LocalSettingsSwitchIcons = staticCompositionLocalOf { false }

@Composable
internal fun ToggleRow(title: String, detail: String, value: Boolean, badge: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = value, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (detail.isNotEmpty())
                Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            badge?.let { MetadataBadge(it) }
        }
        Switch(value, onCheckedChange = null, thumbContent = if (LocalSettingsSwitchIcons.current) {
            { Icon(if (value) Icons.Default.Check else Icons.Default.Close, null, Modifier.size(SwitchDefaults.IconSize)) }
        } else null)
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
            SettingSection.Devices -> {
                outline(6, 3, 12, 18)
                line(9, 8, 15, 8)
                line(9, 12, 15, 12)
                line(11, 17, 13, 17)
            }
            SettingSection.Appearance -> {
                outline(3, 3, 18, 18, 7f)
                for ((x, y) in listOf(8 to 9, 13 to 7, 16 to 11, 10 to 15, 15 to 17))
                    drawCircle(color, 1.15f * unit, Offset(x * unit, y * unit))
            }
            SettingSection.About -> {
                drawCircle(color, 9 * unit, Offset(12 * unit, 12 * unit), style = Stroke(1.65f * unit))
                drawCircle(color, 1.1f * unit, Offset(12 * unit, 8 * unit))
                line(12, 12, 12, 17)
            }
        }
    }
}
