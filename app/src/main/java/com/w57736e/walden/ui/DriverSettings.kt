package com.w57736e.walden.ui

import com.w57736e.walden.R
import com.w57736e.walden.tr

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.driver.DriverDevice
import com.w57736e.walden.driver.needsPayloadUpdate
import com.w57736e.walden.driver.MesaGpu
import com.w57736e.walden.driver.MesaInstall
import com.w57736e.walden.driver.MesaSource
import com.w57736e.walden.model.Settings
import com.w57736e.walden.model.GuestArchitecture
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.preset.RuntimePackages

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
    val device = drivers.device ?: DriverDevice(GuestArchitecture.host)
    val forContainer = distribution != null
    val selected = settings.mesaPackage
    val ready = drivers.progress == null
    var showAll by rememberSaveable(distribution?.id) { mutableStateOf(false) }
    val compatibleOnly = if (forContainer) !showAll else settings.driverCompatibleOnly
    val sources = MesaSource.entries.filter { candidate ->
        (forContainer || !candidate.distributionSpecific) &&
            (!forContainer || candidate.offersLinux) &&
            (!compatibleOnly || candidate.families.any { device.accepts(it, GuestArchitecture.ARM64) })
    }
    var sourceId by rememberSaveable(distribution?.id) { mutableStateOf("") }
    val source = MesaSource.identify(sourceId)?.takeIf { it in sources } ?: sources.firstOrNull()
    val families = source?.families.orEmpty().filter { !compatibleOnly || device.accepts(it, GuestArchitecture.ARM64) }
    var gpuChoice by remember(source) { mutableStateOf<MesaGpu?>(null) }
    val gpu = gpuChoice?.takeIf { it in families } ?: device.family?.takeIf { it in families } ?: families.firstOrNull()
    val catalog = source?.let(drivers.catalogs::get)
    val detected = distribution?.release?.target
    var manualDistro by remember(source, gpu, distribution?.id) { mutableStateOf<String?>(null) }
    var manualTarget by remember(source, gpu, distribution?.id) { mutableStateOf<String?>(null) }
    var manualVariant by remember(source, gpu) { mutableStateOf<String?>(null) }
    var manualAbi by remember(source, gpu) { mutableStateOf<GuestArchitecture?>(null) }
    val releases = remember(catalog, gpu, compatibleOnly, device, distribution) {
        catalog?.releases.orEmpty().filter {
            val exportOnly = it.target == MesaInstall.androidTarget || it.target == MesaInstall.bannerlatorTarget
            it.gpu == gpu && (!forContainer || !exportOnly) && (!compatibleOnly || (
                it.accepts(device) && (!forContainer || it.supports(distribution))))
        }
    }
    val targets = releases.map { it.target }.distinct()
    val groups = targets.groupBy { it.substringBefore('_') }
    val distro = manualDistro?.takeIf(groups::containsKey) ?: detected?.substringBefore('_')?.takeIf(groups::containsKey)
        ?: groups.keys.firstOrNull()
    val versions = if (source?.distributionSpecific == true) groups[distro].orEmpty() else targets
    val target = manualTarget?.takeIf { it in versions } ?: detected?.takeIf { it in versions } ?: versions.firstOrNull()
    val forTarget = releases.filter { it.target == target }
    val variants = forTarget.mapNotNull { it.match.variant.takeIf(String::isNotEmpty) }.distinct()
    val variant = manualVariant?.takeIf { it in variants }
    val architectures = forTarget.map { it.architecture }.distinct()
    val architecture = manualAbi?.takeIf { it in architectures }
    val relevant = forTarget.filter { (variant == null || it.match.variant == variant) &&
        (architecture == null || it.architecture == architecture) }
    var visible by remember(source, gpu, target, variant, architecture, compatibleOnly) { mutableIntStateOf(8) }
    val importTarget = target ?: detected ?: MesaInstall.glibcTarget.takeIf { forContainer && source?.distributionSpecific == false }
    val importArchitecture = architecture ?: distribution?.architecture ?: GuestArchitecture.host
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null && importTarget != null && gpu != null) controller.driverLibrary.importDriver(file, importTarget, gpu, importArchitecture)
    }
    var exporting by remember { mutableStateOf<MesaInstall?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) exporting?.let { controller.driverLibrary.exportDriver(uri, it) }
        exporting = null
    }
    fun exportDriver(item: MesaInstall) {
        if (item.downloadFile == null) return
        exporting = item
        export.launch(item.originalName.ifEmpty { item.gpu.library })
    }
    LaunchedEffect(Unit) { controller.driverLibrary.detectDriverDevice() }
    LaunchedEffect(source, ready) {
        if (source != null && catalog == null && ready) controller.driverLibrary.refreshDrivers(source)
    }

    SettingsPanel(tr(R.string.text_graphics_driver)) {
        val cached = drivers.installed.filter { item ->
            if (forContainer) item.supports(distribution) else !item.androidDownload && !item.distributionSpecific
        }
        InstalledDriverRows(cached, selected, ready && !state.running && !state.importing,
            canSelect = { it.supports(distribution) && it.accepts(device) },
            fallback = tr(R.string.text_existing_guest_driver), fallbackDetail = settings.panvkIcd,
            select = { save(settings.copy(mesaPackage = it?.id.orEmpty())) }, remove = controller.driverLibrary::removeDriver)
        if (selected.isNotEmpty() && drivers.installed.none { it.id == selected })
            Text(tr(R.string.text_selected_driver_is_missing_from_the_cache), color = MaterialTheme.colorScheme.error)
    }

    SettingsPanel(tr(R.string.text_driver_releases), action = {
        IconButton(onClick = { visible = 8; source?.let(controller.driverLibrary::refreshDrivers) }, enabled = ready && source != null) {
            Icon(Icons.Default.Refresh, tr(R.string.text_check_for_updates))
        }
    }) {
        if (forContainer) DriverFilterCheckbox(tr(R.string.driver_show_all), showAll) { showAll = it }
        else DriverFilterCheckbox(tr(R.string.driver_hide_incompatible), settings.driverCompatibleOnly) {
            save(settings.copy(driverCompatibleOnly = it))
        }
        if (sources.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CatalogSelect(tr(R.string.driver_source), source, sources, { it.label }) { sourceId = it.id }
                if (families.size > 1) CatalogSelect(tr(R.string.driver_gpu), gpu, families, { it.label }) { gpuChoice = it }
                if (source?.distributionSpecific == false && targets.size > 1)
                    CatalogSelect(tr(R.string.driver_target), target, targets, ::targetLabel) { manualTarget = it }
                if (variants.size > 1) CatalogSelect(tr(R.string.text_variant_or_version), variant.orEmpty(),
                    listOf("") + variants, { it.ifEmpty { tr(R.string.driver_all_variants) } }) { manualVariant = it }
                if (architectures.size > 1) CatalogSelect(tr(R.string.driver_abi), architecture?.nameOnLinux.orEmpty(),
                    listOf("") + architectures.map { it.nameOnLinux }, { it.ifEmpty { tr(R.string.driver_all_variants) } }) { choice ->
                    manualAbi = architectures.firstOrNull { it.nameOnLinux == choice }
                }
            }
        }
        if (source?.distributionSpecific == true && showAll) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CatalogSelect(tr(R.string.text_distribution), distro, groups.keys.toList(), ::distributionName) {
                    manualDistro = it
                    manualTarget = null
                }
                CatalogSelect(tr(R.string.text_variant_or_version), target, versions,
                    { it.substringAfter('_', tr(R.string.text_standard)) }) { manualTarget = it }
            }
        }
        val shown = relevant.take(visible)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            shown.forEachIndexed { index, release ->
                val downloaded = drivers.installed.firstOrNull { it.id == release.digest && !it.needsPayloadUpdate(release) }
                val pendingExport = downloaded?.takeIf { it.downloadFile != null }
                SegmentedListItem(
                    onClick = {
                        if (pendingExport == null) controller.driverLibrary.downloadDriver(release) else exportDriver(pendingExport)
                    },
                    enabled = ready && (downloaded == null || pendingExport != null),
                    shapes = ListItemDefaults.segmentedShapes(index, shown.size),
                    content = { Text(release.tag) },
                    supportingContent = { DriverSummary(release.target, release.architecture, release.bytes, variant = release.match.variant) },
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
        if (catalog?.error == null && (relevant.size > visible || catalog?.nextPage != null)) {
            var atEnd by remember(source, target, variant, architecture) { mutableStateOf(false) }
            Box(Modifier.fillMaxWidth().height(1.dp).onGloballyPositioned {
                atEnd = it.boundsInWindow().height > 0f
            })
            LaunchedEffect(atEnd, ready, shown.size, catalog?.nextPage) {
                if (atEnd && ready) {
                    if (relevant.size > visible) visible += 8
                    else source?.let(controller.driverLibrary::olderDrivers)
                }
            }
        }
        if (!ready) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(checkNotNull(drivers.progress))
        } else if (shown.isEmpty() && drivers.error == null && catalog?.error == null) Text(
            tr(if (source?.distributionSpecific == true && detected == null && !showAll)
                R.string.driver_guest_target_unknown else R.string.text_no_matching_drivers))
        (drivers.error ?: catalog?.error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (forContainer) TextButton(onClick = { import.launch(arrayOf("*/*")) },
            enabled = ready && importTarget != null && gpu != null) { Text(tr(R.string.text_import_archive)) }
    }
    val android = drivers.installed.filter { it.androidDownload && (!compatibleOnly || it.accepts(device)) }
    if (!forContainer && android.isNotEmpty()) SettingsPanel(tr(R.string.driver_android_downloads)) {
        InstalledDriverRows(android, "", ready && !state.running && !state.importing, canSelect = { it.downloadFile != null },
            select = { it?.let(::exportDriver) }, remove = controller.driverLibrary::removeDriver)
    }
}

@Composable
internal fun LinuxRuntimePackages(state: WorkspaceState, controller: WorkspaceController, distribution: Distribution) {
    if (RuntimePackages.forDistribution(distribution.release?.id) == null) return
    SettingsPanel(tr(R.string.linux_runtime_packages)) {
        var installPackages by rememberSaveable(distribution.id) { mutableStateOf(false) }
        val enabled = state.drivers.progress == null && !state.running && !state.importing && state.rootfs.install == null
        FilledTonalButton(onClick = { installPackages = true }, enabled = enabled) {
            Text(tr(R.string.workspace_install_runtime_packages))
        }
        if (installPackages) AlertDialog(onDismissRequest = { installPackages = false },
            title = { Text(tr(R.string.workspace_install_runtime_packages)) },
            text = { Text(tr(R.string.workspace_runtime_packages_desc)) },
            confirmButton = {
                Button(onClick = {
                    installPackages = false
                    controller.installDriverRuntimePackages(distribution)
                }, enabled = enabled) { Text(tr(R.string.workspace_install_runtime_packages)) }
            },
            dismissButton = { TextButton(onClick = { installPackages = false }) { Text(tr(R.string.text_cancel)) } })
    }
}

@Composable
private fun DriverFilterCheckbox(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(end = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null)
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun DriverSummary(target: String, architecture: GuestArchitecture, bytes: Long? = null, source: String? = null, variant: String = "") {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        source?.let { MetadataBadge(it) }
        if (variant.isNotEmpty()) MetadataBadge(variant)
        MetadataBadge(targetLabel(target))
        MetadataBadge(architecture.nameOnLinux)
        bytes?.let { Text(tr(R.string.driver_size_mib, it / (1024.0 * 1024)), style = MaterialTheme.typography.labelMedium) }
    }
}

private fun targetLabel(target: String) = when (target) {
    MesaInstall.androidTarget -> tr(R.string.driver_bionic_package)
    MesaInstall.bannerlatorTarget -> tr(R.string.driver_android_wayland_package)
    MesaInstall.glibcTarget -> tr(R.string.driver_glibc_package)
    else -> target
}
