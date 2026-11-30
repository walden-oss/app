package local.workspace.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import local.workspace.R
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.display.desktopGeometry
import local.workspace.display.dimensionLabel
import local.workspace.model.DesktopOrientation
import local.workspace.model.DisplayPath
import local.workspace.model.ProbePreset
import local.workspace.model.Settings
import local.workspace.model.TouchMode
import local.workspace.tr
import org.json.JSONArray
import org.json.JSONObject

private enum class ProbeDialog { Resolution, Timing, Buffers }

@Composable
internal fun DebugProbeSettings(
    state: WorkspaceState, controller: WorkspaceController, onGraphics: (Int?) -> Unit, onGuest: (Int) -> Unit,
) {
    val settings = state.probeSettings
    val save = controller::saveProbeSettings
    val geometry = desktopGeometry(settings)
    var dialog by remember { mutableStateOf<ProbeDialog?>(null) }
    var profileIndex by rememberSaveable { mutableIntStateOf(0) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var draft by remember { mutableStateOf<JSONObject?>(null) }
    val profiles = state.defaults.retainedProbeProfiles
    val index = profileIndex.takeIf { it in profiles.indices } ?: profiles.indices.firstOrNull()
    val selected = index?.let { profiles.getOrNull(it)?.let(::ProbePreset) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(controller::profiles)
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(controller::export)
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsPanel(tr(R.string.text_display_probe), action = {
            Button(onClick = { onGraphics(null) }, enabled = !state.running && settings.display != DisplayPath.Headless) {
                Text(tr(R.string.text_run_display_probe))
            }
        }) {
            CatalogSelect(tr(R.string.text_backend), settings.display, DisplayPath.entries, { it.label }) {
                save(settings.copy(display = it))
            }
            Text(tr(R.string.text_guest_resolution), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(settings.dimensions == null, { save(settings.copy(resolution = "native")) },
                    label = { Text(tr(R.string.text_native)) })
                FilterChip(settings.dimensions != null, { dialog = ProbeDialog.Resolution },
                    label = { Text(settings.dimensions?.let(geometry::orient)?.dimensionLabel() ?: tr(R.string.text_custom)) })
            }
            SettingAction(tr(R.string.probe_timing),
                "${settings.refreshHz} Hz  ·  ${settings.benchmarkSeconds} s") { dialog = ProbeDialog.Timing }
            SettingAction(tr(R.string.text_buffers_and_display_mode), tr(R.string.text_1_buffers, settings.buffers)) {
                dialog = ProbeDialog.Buffers
            }
            ToggleRow(tr(R.string.text_asynchronous_acquire_fences), "", settings.acquireFence) {
                save(settings.copy(acquireFence = it))
            }
        }
        SettingsPanel(tr(R.string.text_display_behavior)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CatalogSelect(tr(R.string.text_screen_orientation), settings.desktop.orientation, DesktopOrientation.entries, { it.label }) {
                    save(settings.copy(desktop = settings.desktop.copy(orientation = it)))
                }
                CatalogSelect(tr(R.string.probe_touch), settings.touch, TouchMode.entries, { it.label }) { save(settings.copy(touch = it)) }
            }
            ToggleRow(tr(R.string.text_fullscreen), "", settings.fullscreen) { save(settings.copy(fullscreen = it)) }
            ToggleRow(tr(R.string.text_hdr_output), "", settings.hdr) { save(settings.copy(hdr = it)) }
            ToggleRow(tr(R.string.text_keep_screen_awake), "", settings.desktop.keepAwake) {
                save(settings.copy(desktop = settings.desktop.copy(keepAwake = it)))
            }
        }
        SettingsPanel(tr(R.string.text_probe_configurations)) {
            val profile = draft
            if (profile != null) {
                ProbeProfileEditor(profile, settings, { draft = it }, {
                    controller.storeProbeProfile(editingIndex, it)
                    profileIndex = editingIndex ?: profiles.size
                    draft = null
                }) { draft = null }
            } else if (selected != null) {
                CatalogSelect(tr(R.string.probe_profile), index, profiles.indices.toList(),
                    { ProbePreset(profiles[it]).label }) { profileIndex = it }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = {
                        editingIndex = checkNotNull(index)
                        draft = JSONObject(profiles[checkNotNull(index)])
                    }) { Text(tr(R.string.probe_edit_profile)) }
                    Button(onClick = {
                        val chosen = checkNotNull(index)
                        if (selected.isGuest) onGuest(chosen) else runCatching { controller.probeConfiguration(chosen) }
                            .onSuccess { onGraphics(chosen) }.onFailure { controller.message(it.localizedMessage) }
                    }, enabled = !state.running && (!selected.isGuest || state.selected != null)) {
                        Text(tr(R.string.text_run_configuration))
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    editingIndex = null
                    draft = JSONObject().put("name", tr(R.string.probe_new_profile)).put("launch.source", "apk-shm")
                }, enabled = profiles.size < 500 && draft == null) { Text(tr(R.string.probe_new_profile)) }
                TextButton(onClick = { import.launch(arrayOf("application/json", "text/plain")) }) {
                    Text(tr(R.string.text_import_configuration))
                }
                TextButton(onClick = { export.launch("workspace-probes.json") }) {
                    Text(tr(R.string.text_export_configuration))
                }
            }
        }
    }
    when (dialog) {
        ProbeDialog.Resolution -> ResolutionEditor(settings, geometry, { dialog = null }) { (width, height) ->
            save(settings.copy(resolution = "${width}x${height}"))
            dialog = null
        }
        ProbeDialog.Timing -> EditDialog(tr(R.string.probe_timing), listOf(
            EditField(tr(R.string.text_refresh_rate_hz), settings.refreshHz.toString(), numeric = true),
            EditField(tr(R.string.text_frame_cap_hz), settings.frameCapHz.toString(), numeric = true),
            EditField(tr(R.string.text_probe_duration_seconds), settings.benchmarkSeconds.toString(), numeric = true),
            EditField(tr(R.string.text_frame_statistics_interval_seconds), settings.statisticsSeconds.toString(), numeric = true),
        ), { dialog = null }) { (rate, cap, duration, interval) ->
            save(settings.copy(refreshHz = rate.toInt(), frameCapHz = cap.toInt(), benchmarkSeconds = duration.toInt(),
                statisticsSeconds = interval.toInt()).validate())
        }
        ProbeDialog.Buffers -> EditDialog(tr(R.string.text_buffers_and_display_mode), listOf(
            EditField(tr(R.string.text_number_of_buffers), settings.buffers.toString(), "2–8", numeric = true),
            EditField(tr(R.string.text_android_display_mode_id), settings.displayModeId.toString(), numeric = true),
        ), { dialog = null }) { (buffers, mode) ->
            save(settings.copy(buffers = buffers.toInt(), displayModeId = mode.toInt()).validate())
        }
        null -> Unit
    }
}

private enum class ProbeFieldKind { Text, Number, Flag, List }
private data class ProbeField(val key: String, val kind: ProbeFieldKind = ProbeFieldKind.Text)

private val probeGroups = linkedMapOf(
    R.string.probe_launch_group to listOf(ProbeField("name"), ProbeField("launch.source"), ProbeField("launch.program"),
        ProbeField("launch.args", ProbeFieldKind.List), ProbeField("launch.env", ProbeFieldKind.List),
        ProbeField("launch.niri_config"), ProbeField("launch.dbus", ProbeFieldKind.Flag), ProbeField("launch.mali", ProbeFieldKind.Flag),
        ProbeField("launch.dma_heap", ProbeFieldKind.Flag)),
    R.string.probe_output_group to listOf(ProbeField("output.resolution"), ProbeField("output.android_hz", ProbeFieldKind.Number),
        ProbeField("output.cap_hz", ProbeFieldKind.Number), ProbeField("output.android_mode_id", ProbeFieldKind.Number),
        ProbeField("output.fullscreen", ProbeFieldKind.Flag), ProbeField("output.hdr", ProbeFieldKind.Flag),
        ProbeField("input.touch_mouse", ProbeFieldKind.Flag)),
    R.string.probe_render_group to listOf(ProbeField("launch.renderer"), ProbeField("graphics.icd"),
        ProbeField("graphics.egl_vendor"), ProbeField("graphics.transport"),
        ProbeField("graphics.opengl"), ProbeField("graphics.vulkan"), ProbeField("graphics.present_mode")),
    R.string.probe_buffers_group to listOf(ProbeField("benchmark.seconds", ProbeFieldKind.Number),
        ProbeField("benchmark.buffers", ProbeFieldKind.Number), ProbeField("buffers.ahb_surface", ProbeFieldKind.Flag),
        ProbeField("buffers.ahb_acquire_fence", ProbeFieldKind.Flag), ProbeField("diagnostics.frames", ProbeFieldKind.Flag),
        ProbeField("diagnostics.interval", ProbeFieldKind.Number), ProbeField("diagnostics.wayland", ProbeFieldKind.Flag),
        ProbeField("diagnostics.hud")),
)

@Composable
private fun ProbeProfileEditor(profile: JSONObject, baseline: Settings, update: (JSONObject) -> Unit,
    save: (JSONObject) -> Unit, close: () -> Unit,
) {
    var group by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val source = profile.optString("launch.source", "fedora")
    Text(profile.optString("name"), style = MaterialTheme.typography.titleMedium)
    CatalogSelect(tr(R.string.probe_source), source,
        (listOf("fedora", "apk-shm", "apk-vulkan") + source).distinct(), {
            when (it) {
                "fedora" -> tr(R.string.probe_guest_program)
                "apk-shm" -> "SHM"
                "apk-vulkan" -> "Vulkan"
                else -> it
            }
        }) { update(JSONObject(profile.toString()).put("launch.source", it)) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (key in probeGroups.keys) FilterChip(false, { group = key }, label = { Text(tr(key)) })
        FilterChip(false, { group = R.string.probe_raw_json }, label = { Text(tr(R.string.probe_raw_json)) })
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            runCatching { ProbePreset(profile.toString()).applyTo(baseline) }
                .onSuccess { save(profile) }.onFailure { error = it.localizedMessage ?: tr(R.string.probe_invalid_profile) }
        }) { Text(tr(R.string.text_save)) }
        TextButton(onClick = close) { Text(tr(R.string.text_cancel)) }
    }
    val opened = group ?: return
    if (opened == R.string.probe_raw_json) {
        EditDialog(tr(opened), listOf(EditField("JSON", profile.toString(2), multiline = true)), { group = null }) { (raw) ->
            val decoded = JSONObject(raw)
            ProbePreset(decoded.toString()).applyTo(baseline)
            update(decoded)
            error = null
        }
        return
    }
    val fields = probeGroups.getValue(opened)
    EditDialog(tr(opened), fields.map { field ->
        val initial = if (field.kind == ProbeFieldKind.List) profile.optJSONArray(field.key)?.let { values ->
            (0 until values.length()).joinToString("\n") { values.getString(it) }
        }.orEmpty() else profile.optString(field.key)
        EditField(field.key, initial, when (field.kind) {
            ProbeFieldKind.Flag -> tr(R.string.probe_flag_hint)
            else -> tr(R.string.probe_inherit_hint)
        }, numeric = field.kind == ProbeFieldKind.Number, multiline = field.kind == ProbeFieldKind.List)
    }, { group = null }) { values ->
        update(JSONObject(profile.toString()).apply {
            fields.zip(values).forEach { (field, raw) ->
                val value = raw.trim()
                if (value.isEmpty()) remove(field.key)
                else put(field.key, when (field.kind) {
                    ProbeFieldKind.Text -> value
                    ProbeFieldKind.Number -> value.toInt()
                    ProbeFieldKind.Flag -> value.toBooleanStrict()
                    ProbeFieldKind.List -> JSONArray(raw.lineSequence().filter(String::isNotBlank).toList())
                })
            }
        })
        error = null
    }
}
