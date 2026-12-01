package local.workspace.ui

import local.workspace.R
import local.workspace.tr

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import local.workspace.driver.MesaInstall
import local.workspace.driver.MesaSource
import local.workspace.model.Settings
import local.workspace.model.Distribution

private fun distributionName(id: String) = when (id) {
    "archlinux" -> "Arch Linux"
    "opensuse" -> "openSUSE"
    else -> id.replaceFirstChar(Char::uppercase)
}

@Composable
internal fun <T> CatalogSelect(label: String, selected: T?, choices: List<T>, title: (T) -> String, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.labelMedium)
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
internal fun DriverSettings(state: WorkspaceState, controller: WorkspaceController,
    settings: Settings, distribution: Distribution?, save: (Settings) -> Unit,
) {
    val drivers = state.drivers
    val forContainer = distribution != null
    val selected = settings.mesaPackage
    val ready = drivers.progress == null
    var source by remember { mutableStateOf(MesaSource.LFDev) }
    var gpu by remember(source) { mutableStateOf(source.family ?: MesaGpu.PanVk) }
    val catalog = drivers.catalogs[source]
    val detected = (distribution ?: state.selected)?.release?.target
    var manualDistro by remember(source, gpu, state.selected?.id) { mutableStateOf<String?>(null) }
    var manualTarget by remember(source, gpu, state.selected?.id) { mutableStateOf<String?>(null) }
    val family = catalog?.releases.orEmpty().filter { it.gpu == gpu }
    val targets = if (source == MesaSource.LFDev)
        (family.map { it.target } + state.distributions.mapNotNull { it.release?.target })
            .filter(MesaDepot::validTarget).distinct().sorted()
    else family.map { it.target }.distinct().sortedDescending()
    val groups = targets.groupBy { it.substringBefore('_') }
    val distro = manualDistro?.takeIf(groups::containsKey) ?: detected?.substringBefore('_')?.takeIf(groups::containsKey)
        ?: groups.keys.firstOrNull()
    val variants = groups[distro].orEmpty()
    val newestTag = family.firstOrNull { it.target in variants }?.tag
    val newestTargets = family.filter { it.tag == newestTag && it.target in variants }.map { it.target }
    val newestVersion = newestTargets.filter { it.substringAfter('_').matches(numericVariant) }.maxByOrNull {
        it.substringAfter('_').split('.').joinToString(".") { component -> component.padStart(6, '0') }
    }
    val target = manualTarget?.takeIf { it in targets } ?: if (source == MesaSource.LFDev)
        detected?.takeIf { it in variants } ?: state.distributions.firstNotNullOfOrNull { it.release?.target?.takeIf(variants::contains) }
            ?: newestVersion ?: newestTargets.firstOrNull() ?: variants.firstOrNull()
    else targets.firstOrNull()
    var visible by remember(source, gpu, target) { mutableIntStateOf(8) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null && target != null) controller.importDriver(file, target, gpu)
    }
    var exporting by remember { mutableStateOf<MesaInstall?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) exporting?.let { controller.exportDriver(uri, it) }
        exporting = null
    }
    LaunchedEffect(source, ready) {
        if (!forContainer && catalog == null && ready) controller.refreshDrivers(source)
    }
    LaunchedEffect(state.selected?.id) {
        if (!forContainer && state.selected?.release == null) controller.detectRootfs()
    }

    SettingsPanel(tr(R.string.text_graphics_driver)) {
        val items = listOf(null) + drivers.installed.filter { it.supports(distribution?.release) || selected == it.id }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items.forEachIndexed { index, item ->
                val id = item?.id.orEmpty()
                SegmentedListItem(
                    onClick = { save(settings.copy(mesaPackage = id)) },
                    enabled = item == null || item.supports(distribution?.release),
                    shapes = ListItemDefaults.segmentedShapes(index, items.size),
                    content = { Text(item?.label ?: tr(R.string.text_existing_guest_driver)) },
                    supportingContent = if (item != null) ({ Text(targetLabel(item.target)) })
                    else settings.panvkIcd.takeIf(String::isNotEmpty)?.let { { Text(it) } },
                    trailingContent = if (id == selected) { { Icon(Icons.Default.Check, tr(R.string.text_active)) } } else null,
                )
            }
        }
        if (selected.isNotEmpty() && drivers.installed.none { it.id == selected })
            Text(tr(R.string.text_selected_driver_is_missing_from_the_cache), color = MaterialTheme.colorScheme.error)
    }

    if (forContainer) return

    SettingsPanel(tr(R.string.text_driver_releases), action = {
        IconButton(onClick = { controller.refreshDrivers(source) }, enabled = ready) {
            Icon(Icons.Default.Refresh, tr(R.string.text_check_for_updates))
        }
    }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CatalogSelect(tr(R.string.driver_source), source, MesaSource.entries, { it.label }) { source = it }
            if (source.family == null)
                CatalogSelect(tr(R.string.driver_gpu), gpu, MesaGpu.entries, { it.label }) { gpu = it }
            else
                CatalogSelect(tr(R.string.driver_abi), target, targets, ::targetLabel) { manualTarget = it }
        }
        if (source == MesaSource.LFDev) FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CatalogSelect(tr(R.string.text_distribution), distro, groups.keys.toList(), ::distributionName) {
                manualDistro = it
                manualTarget = null
            }
            CatalogSelect(tr(R.string.text_variant_or_version), target, variants,
                { it.substringAfter('_', tr(R.string.text_standard)) }) { manualTarget = it }
        }
        val relevant = family.filter { it.target == target }
        val shown = relevant.take(visible)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            shown.forEachIndexed { index, release ->
                val downloaded = drivers.installed.firstOrNull { it.id == release.digest }
                val pendingExport = downloaded?.takeIf { it.downloadFile != null }
                SegmentedListItem(
                    onClick = {
                        if (pendingExport == null) controller.downloadDriver(release)
                        else {
                            exporting = pendingExport
                            export.launch(pendingExport.originalName.ifEmpty { release.file.name })
                        }
                    },
                    enabled = ready && (downloaded == null || pendingExport != null),
                    shapes = ListItemDefaults.segmentedShapes(index, shown.size),
                    content = { Text(if (source == MesaSource.Banners) release.file.name.removeSuffix(".zip") else release.tag) },
                    supportingContent = { Text("${release.bytes / (1024 * 1024)} MiB") },
                    trailingContent = {
                        Icon(if (downloaded == null) Icons.Default.Add else Icons.Default.Check,
                            when {
                                downloaded == null -> tr(R.string.text_download_and_verify)
                                pendingExport != null -> tr(R.string.driver_export_download)
                                else -> tr(R.string.text_cached)
                            })
                    },
                )
            }
        }
        if (relevant.size > visible || catalog?.nextPage != null) TextButton(onClick = {
            visible += 8
            if (relevant.size < visible && catalog?.nextPage != null) controller.olderDrivers(source)
        }, enabled = ready) { Text(tr(R.string.text_show_more_versions)) }
        if (!ready) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(checkNotNull(drivers.progress))
        } else if (shown.isEmpty() && drivers.error == null && catalog?.error == null) Text(tr(R.string.text_no_matching_drivers))
        (drivers.error ?: catalog?.error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (source == MesaSource.LFDev) TextButton(onClick = { import.launch(arrayOf("*/*")) },
            enabled = ready && target != null) { Text(tr(R.string.text_import_archive)) }
    }
    val android = drivers.installed.filter { it.androidDownload }
    if (android.isNotEmpty()) SettingsPanel(tr(R.string.driver_android_downloads)) {
        for (item in android) SettingAction(item.label, item.originalName) {
            if (item.downloadFile != null) {
                exporting = item
                export.launch(item.originalName.ifEmpty { item.gpu.library })
            }
        }
    }
}

private fun targetLabel(target: String) = when (target) {
    MesaInstall.androidTarget -> tr(R.string.driver_bionic_package)
    MesaInstall.glibcTarget -> tr(R.string.driver_glibc_package)
    else -> target
}

private val numericVariant = Regex("[0-9]{1,6}(\\.[0-9]{1,6})*")
