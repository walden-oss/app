package com.w57736e.walden.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.serialization.Serializable
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.model.RuntimeMode
import com.w57736e.walden.model.Settings
import com.w57736e.walden.model.defaultDesktopShortcuts
import com.w57736e.walden.tr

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
            SettingSection.Display -> {
                androidx.compose.runtime.LaunchedEffect(distribution?.id) {
                    if (distribution != null && distribution.detectedScale == null) controller.detectScale(distribution)
                }
                DisplaySettings(settings, distribution?.detectedScale ?: 100, save)
            }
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
