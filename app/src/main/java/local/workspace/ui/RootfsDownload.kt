package local.workspace.ui

import local.workspace.R
import local.workspace.tr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.store.RootfsSource

@Composable
internal fun RootfsDownloadDialog(state: WorkspaceState, controller: WorkspaceController, close: () -> Unit) {
    var source by rememberSaveable { mutableStateOf(RootfsSource.Fedora) }
    var selectedVersion by remember(source) { mutableStateOf<String?>(null) }
    var presetMode by rememberSaveable { mutableStateOf(false) }
    var presetId by rememberSaveable { mutableStateOf<String?>(null) }
    val catalog = controller.guestPresets
    val presets = catalog.getOrDefault(emptyList())
    val preset = if (presetMode) presets.firstOrNull { it.id == presetId } ?: presets.firstOrNull() else null
    val listing = state.rootfs
    val versions = listing.releases[source].orEmpty()
    val selected = if (presetMode) preset?.rootfs else
        versions.firstOrNull { it.version == selectedVersion } ?: versions.firstOrNull()
    val downloading = listing.downloading
    LaunchedEffect(source, presetMode) {
        controller.clearRootfsDownloadError()
        if (!presetMode) controller.rootfsCatalog(source)
    }
    AlertDialog(
        onDismissRequest = { if (downloading == null) close() },
        title = { Text(tr(R.string.text_download_a_distribution)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (downloading == null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!presetMode, onClick = { presetMode = false },
                            label = { Text(tr(R.string.text_distribution)) })
                        FilterChip(presetMode, onClick = { presetMode = true },
                            label = { Text(tr(R.string.workspace_guest_preset)) })
                    }
                    if (presetMode) {
                        CatalogSelect(tr(R.string.workspace_guest_preset), preset, presets, { it.name }) { presetId = it.id }
                        preset?.let { Text("PRoot · ${it.packages.joinToString(", ")}", style = MaterialTheme.typography.bodySmall) }
                        catalog.exceptionOrNull()?.localizedMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CatalogSelect(tr(R.string.text_distribution), source, RootfsSource.entries, { it.label }) { source = it }
                        CatalogSelect(tr(R.string.text_version), selected, versions, { it.version }) { selectedVersion = it.version }
                    }
                    if (!presetMode && source in listing.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    listing.errors[source]?.takeUnless { presetMode }?.let { error ->
                        Row {
                            Text(error, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                            IconButton(onClick = { controller.rootfsCatalog(source, refresh = true) }) {
                                Icon(Icons.Default.Refresh, tr(R.string.text_retry))
                            }
                        }
                    }
                    listing.downloadError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (!presetMode) Text(tr(R.string.text_arm64_minimal_root_filesystem), style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(preset?.name ?: downloading.name)
                    val progress = listing.progress
                    if (progress == null || progress >= 1f) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text(listing.provisioning?.let { tr(R.string.workspace_guest_preset_provisioning, it) }
                        ?: if (progress == 1f) tr(R.string.text_verifying_and_unpacking) else tr(R.string.text_downloading))
                }
            }
        },
        confirmButton = {
            if (downloading == null) TextButton(onClick = { selected?.let { controller.downloadRootfs(it, preset) } },
                enabled = selected != null && !state.importing && !state.running) { Text(tr(R.string.text_download_and_install)) }
        },
        dismissButton = {
            if (downloading == null) TextButton(onClick = close) { Text(tr(R.string.workspace_close)) }
            else TextButton(onClick = controller::cancelRootfsDownload) { Text(tr(R.string.text_cancel_download)) }
        },
    )
    var selectedBeforeDownload by remember { mutableStateOf(state.selected?.id) }
    LaunchedEffect(downloading) {
        if (downloading != null) selectedBeforeDownload = state.selected?.id
        else if (selectedBeforeDownload != state.selected?.id) close()
    }
}
