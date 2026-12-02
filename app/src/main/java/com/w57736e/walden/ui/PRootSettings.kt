package com.w57736e.walden.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.model.GuestArchitecture
import com.w57736e.walden.runtime.PRootBinaryState
import com.w57736e.walden.runtime.PRootSource
import com.w57736e.walden.runtime.QemuState
import com.w57736e.walden.tr

@Composable
internal fun PRootSettings(state: PRootBinaryState, controller: WorkspaceController) {
    var confirmImport by remember { mutableStateOf(false) }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.importPRootBinary(uri)
    }
    SettingsPanel(tr(R.string.proot_binary), action = {
        IconButton(onClick = { controller.refreshPRootBinaries() }, enabled = !state.busy) {
            Icon(Icons.Default.Refresh, tr(R.string.proot_check_update))
        }
    }) {
        val sources = PRootSource.entries.filter(state.installed::containsKey)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            sources.forEachIndexed { index, source ->
                SegmentedListItem(
                    onClick = { controller.selectPRootBinary(source) },
                    enabled = !state.busy,
                    shapes = ListItemDefaults.segmentedShapes(index, sources.size),
                    content = { Text(tr(source.title)) },
                    supportingContent = { Text(state.installed.getValue(source)) },
                    trailingContent = if (state.selected == source) {
                        { Icon(Icons.Default.Check, tr(R.string.text_active)) }
                    } else null,
                )
            }
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.latest?.let { release ->
                FilledTonalButton(
                    onClick = controller::installPRootBinary,
                    enabled = !state.busy && release.version != state.installed[PRootSource.Official],
                ) { Text(tr(R.string.proot_install_release, release.version)) }
            }
            TextButton(onClick = { confirmImport = true }, enabled = !state.busy) {
                Text(tr(R.string.proot_import_binary))
            }
        }
    }
    if (confirmImport) AlertDialog(
        onDismissRequest = { confirmImport = false },
        title = { Text(tr(R.string.proot_import_binary)) },
        text = { Text(tr(R.string.proot_import_notice)) },
        dismissButton = { TextButton(onClick = { confirmImport = false }) { Text(tr(R.string.text_cancel)) } },
        confirmButton = {
            TextButton(onClick = {
                confirmImport = false
                choose.launch(arrayOf("*/*"))
            }) { Text(tr(R.string.text_choose_file)) }
        },
    )
}

@Composable
internal fun QemuSettings(state: QemuState, controller: WorkspaceController) {
    val architectures = GuestArchitecture.entries.filter { it.emulator != null }
    var target by rememberSaveable { mutableStateOf(GuestArchitecture.X86_64) }
    var choosing by rememberSaveable { mutableStateOf<GuestArchitecture?>(null) }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) choosing?.let { controller.importQemu(it, uri) }
        choosing = null
    }
    SettingsPanel(tr(R.string.qemu_title)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CatalogSelect(tr(R.string.qemu_guest_arch), target, architectures, { it.nameOnLinux }) { target = it }
            TextButton(onClick = {
                choosing = target
                choose.launch(arrayOf("*/*"))
            }, enabled = !state.importing) { Text(tr(R.string.qemu_import)) }
        }
        state.installed[target]?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (state.importing) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
