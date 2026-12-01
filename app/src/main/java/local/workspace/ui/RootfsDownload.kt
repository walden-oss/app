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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.platform.LocalConfiguration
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
import local.workspace.model.RuntimeMode
import local.workspace.store.RootfsSource
import local.workspace.terminal.TerminalPane
import local.workspace.terminal.TerminalProgress

@Composable
internal fun RootfsDownloadDialog(state: WorkspaceState, controller: WorkspaceController, presetMode: Boolean = false, close: () -> Unit) {
    var source by rememberSaveable { mutableStateOf(RootfsSource.Fedora) }
    var selectedVersion by remember(source) { mutableStateOf<String?>(null) }
    var presetId by rememberSaveable { mutableStateOf<String?>(null) }
    var runtime by rememberSaveable { mutableStateOf(state.defaults.runtime.takeUnless { it == RuntimeMode.Auto } ?: RuntimeMode.PRoot) }
    val catalog = controller.guestPresets
    val presets = catalog.getOrDefault(emptyList())
    val preset = if (presetMode) presets.firstOrNull { it.id == presetId } ?: presets.firstOrNull() else null
    val listing = state.rootfs
    val versions = listing.releases[source].orEmpty()
    val selected = if (presetMode) preset?.rootfs else
        versions.firstOrNull { it.version == selectedVersion } ?: versions.firstOrNull()
    LaunchedEffect(source, presetMode) {
        if (!presetMode) controller.rootfsCatalog(source)
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr(if (presetMode) R.string.workspace_guest_preset else R.string.text_download_a_distribution)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (presetMode) {
                    CatalogSelect(tr(R.string.workspace_guest_preset), preset, presets, { it.name }) { presetId = it.id }
                    preset?.configuration?.recipe?.packages?.takeIf { it.isNotEmpty() }?.let { packages ->
                        Text(packages.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                    }
                    catalog.exceptionOrNull()?.localizedMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CatalogSelect(tr(R.string.text_distribution), source, RootfsSource.entries, { it.label }) { source = it }
                        CatalogSelect(tr(R.string.text_version), selected, versions, { it.version }) { selectedVersion = it.version }
                    }
                    if (source in listing.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    listing.errors[source]?.let { error ->
                        Row {
                            Text(error, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                            IconButton(onClick = { controller.rootfsCatalog(source, refresh = true) }) {
                                Icon(Icons.Default.Refresh, tr(R.string.text_retry))
                            }
                        }
                    }
                    Text(tr(R.string.text_arm64_minimal_root_filesystem), style = MaterialTheme.typography.bodySmall)
                }
                RuntimePicker(runtime) { runtime = it }
            }
        },
        confirmButton = {
            Button(onClick = { if (selected != null && controller.downloadRootfs(selected, preset, runtime)) close() },
                enabled = selected != null && !state.importing && !state.running && listing.install == null) {
                Text(tr(R.string.text_download_and_install))
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.workspace_close)) } },
    )
}

@Composable
internal fun RootfsOperationDialog(state: WorkspaceState, controller: WorkspaceController) {
    val listing = state.rootfs
    val plan = listing.install?.takeIf { listing.installVisible } ?: return
    val terminal = listing.installTerminal ?: return
    val busy = state.importing
    val terminalHeight = (LocalConfiguration.current.screenHeightDp * 0.35f).coerceIn(112f, 300f).dp
    AlertDialog(
        onDismissRequest = controller::hideRootfsInstall,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(tr(if (plan.targetId == null) R.string.workspace_install_title else R.string.workspace_reset_title))
                Text(plan.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (busy) {
                    val progress = listing.progress
                    if (progress != null) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                    else TerminalProgress(terminal, indeterminateWhenIdle = true)
                }
                listing.installStep?.let { step ->
                    Text("[${step.number}/${step.total}] ${step.label}", style = MaterialTheme.typography.bodyMedium)
                }
                if (!busy) Text(
                    tr(if (listing.installFailed) R.string.workspace_install_failed_log else R.string.workspace_install_paused),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (listing.installFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TerminalPane(terminal, terminalHeight, showProgress = false)
            }
        },
        confirmButton = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = controller::hideRootfsInstall) { Text(tr(R.string.workspace_close)) }
                if (busy) {
                    FilledTonalButton(onClick = controller::pauseRootfsInstall) { Text(tr(R.string.workspace_install_pause)) }
                } else {
                    TextButton(onClick = controller::discardRootfsInstall, enabled = !state.running) {
                        Text(tr(R.string.workspace_install_discard))
                    }
                    Button(onClick = controller::resumeRootfsInstall, enabled = !state.running) {
                        Text(tr(R.string.workspace_install_resume))
                    }
                }
            }
        },
    )
}
