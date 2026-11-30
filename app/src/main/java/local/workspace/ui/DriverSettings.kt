package local.workspace.ui

import local.workspace.R
import local.workspace.tr

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.driver.MesaDepot
import local.workspace.driver.MesaGpu

private fun distributionName(id: String) = when (id) {
    "archlinux" -> "Arch Linux"
    "opensuse" -> "openSUSE"
    else -> id.replaceFirstChar(Char::uppercase)
}

@Composable
internal fun <T> CatalogSelect(label: String, selected: T?, choices: List<T>, title: (T) -> String, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Box {
            FilledTonalButton(onClick = { open = true }, enabled = choices.isNotEmpty()) {
                Text(selected?.let(title) ?: "—")
                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for (choice in choices) DropdownMenuItem(
                    text = { Text(title(choice)) },
                    leadingIcon = if (choice == selected) { { Icon(Icons.Default.Check, contentDescription = null) } } else null,
                    onClick = { select(choice); open = false },
                )
            }
        }
    }
}

@Composable
internal fun DriverSettings(state: WorkspaceState, controller: WorkspaceController) {
    val drivers = state.drivers
    val selected = state.settings.mesaPackage
    val ready = drivers.progress == null
    var gpu by remember { mutableStateOf(MesaGpu.PanVk) }
    val detected = state.selected?.release?.target
    var manualDistro by remember(gpu, state.selected?.id) { mutableStateOf<String?>(null) }
    var manualTarget by remember(gpu, state.selected?.id) { mutableStateOf<String?>(null) }
    val family = drivers.releases.filter { it.gpu == gpu }
    val targets = (family.map { it.target } + drivers.installed.filter { it.gpu == gpu }.map { it.target } +
        state.distributions.mapNotNull { it.release?.target }).filter(MesaDepot::validTarget).distinct().sorted()
    val groups = targets.groupBy { it.substringBefore('_') }
    val distro = manualDistro?.takeIf(groups::containsKey) ?: detected?.substringBefore('_')?.takeIf(groups::containsKey)
        ?: groups.keys.firstOrNull()
    val variants = groups[distro].orEmpty()
    val newestTag = family.firstOrNull { it.target in variants }?.tag
    val newestTargets = family.filter { it.tag == newestTag && it.target in variants }.map { it.target }
    val newestVersion = newestTargets.filter { it.substringAfter('_').matches(numericVariant) }.maxByOrNull {
        it.substringAfter('_').split('.').joinToString(".") { component -> component.padStart(6, '0') }
    }
    val target = manualTarget?.takeIf { it in variants } ?: detected?.takeIf { it in variants }
        ?: state.distributions.firstNotNullOfOrNull { it.release?.target?.takeIf(variants::contains) }
        ?: newestVersion ?: newestTargets.firstOrNull() ?: variants.firstOrNull()
    var visible by remember(gpu, target) { mutableIntStateOf(6) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null && target != null) controller.importDriver(file, target, gpu)
    }
    LaunchedEffect(Unit) {
        if (drivers.releases.isEmpty() && drivers.error == null) controller.refreshDrivers()
        controller.detectRootfs()
    }

    SettingsPanel(state.selected?.name ?: tr(R.string.text_no_distribution_selected)) {
        val items = listOf(null) + drivers.installed.filter { detected == null || detected == it.target || selected == it.id }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items.forEachIndexed { index, item ->
                val id = item?.id.orEmpty()
                SegmentedListItem(
                    onClick = { controller.save(state.settings.copy(mesaPackage = id), announce = false) },
                    enabled = state.selected != null && (detected == null || item == null || detected == item.target),
                    shapes = ListItemDefaults.segmentedShapes(index, items.size),
                    content = { Text(item?.label ?: tr(R.string.text_existing_guest_driver)) },
                    supportingContent = item?.let { { Text(it.target) } },
                    trailingContent = if (id == selected) { { Icon(Icons.Default.Check, tr(R.string.text_active)) } } else null,
                )
            }
        }
        if (selected.isNotEmpty() && drivers.installed.none { it.id == selected })
            Text(tr(R.string.text_selected_driver_is_missing_from_the_cache), color = MaterialTheme.colorScheme.error)
    }

    SettingsPanel(tr(R.string.text_lfdev_releases), action = {
        IconButton(onClick = controller::refreshDrivers, enabled = ready) { Icon(Icons.Default.Refresh, tr(R.string.text_check_for_updates)) }
    }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (kind in MesaGpu.entries) FilterChip(gpu == kind, { gpu = kind }, label = { Text(kind.label) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CatalogSelect(tr(R.string.text_distribution), distro, groups.keys.toList(), ::distributionName) {
                manualDistro = it
                manualTarget = null
            }
            CatalogSelect(tr(R.string.text_variant_or_version), target, variants, { it.substringAfter('_', tr(R.string.text_standard)) }) { manualTarget = it }
        }
        val relevant = family.filter { it.target == target }
        val shown = relevant.take(visible)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            shown.forEachIndexed { index, release ->
                val downloaded = drivers.installed.any { it.id == release.digest }
                SegmentedListItem(
                    onClick = { controller.downloadDriver(release) }, enabled = ready && !downloaded,
                    shapes = ListItemDefaults.segmentedShapes(index, shown.size),
                    content = { Text(release.tag) },
                    supportingContent = { Text("${release.bytes / (1024 * 1024)} MiB") },
                    trailingContent = {
                        Icon(if (downloaded) Icons.Default.Check else Icons.Default.Add, if (downloaded) tr(R.string.text_cached) else tr(R.string.text_download_and_verify))
                    },
                )
            }
        }
        if (relevant.size > visible) TextButton(onClick = { visible += 8 }) { Text(tr(R.string.text_show_more_versions)) }
        if (drivers.nextPage != null) TextButton(onClick = controller::olderDrivers, enabled = ready) { Text(tr(R.string.text_load_older_releases)) }
        if (!ready) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(checkNotNull(drivers.progress))
        } else if (shown.isEmpty() && drivers.error == null) Text(tr(R.string.text_no_matching_drivers))
        drivers.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        TextButton(onClick = { import.launch(arrayOf("*/*")) }, enabled = ready && target != null) { Text(tr(R.string.text_import_archive)) }
    }
}

private val numericVariant = Regex("[0-9]{1,6}(\\.[0-9]{1,6})*")
