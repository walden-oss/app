package com.w57736e.walden.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.tr

@Composable
internal fun Containers(state: WorkspaceState, controller: WorkspaceController,
    configure: (Distribution) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var importUsername by rememberSaveable { mutableStateOf("") }
    var importRuntimePackages by rememberSaveable { mutableStateOf(true) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var attaching by rememberSaveable { mutableStateOf(false) }
    var downloading by rememberSaveable { mutableStateOf(false) }
    var downloadingPreset by rememberSaveable { mutableStateOf(false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { controller.importRootfs(it, name, importUsername, importRuntimePackages) }
    }
    var bundle by rememberSaveable { mutableStateOf<String?>(null) }
    val chooseBundle = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) bundle = uri.toString()
    }
    val canCreate = !state.running && !state.importing && state.rootfs.install == null
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsPanel(tr(R.string.text_distribution)) {
            ContainerRows(state, controller, configure)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.rootfs.install != null) FilledTonalButton(onClick = controller::showRootfsInstall) {
                    Text(tr(if (state.rootfs.install.targetId == null) R.string.workspace_install_view else R.string.workspace_reset_title))
                }
                Button(onClick = { downloading = true }, enabled = canCreate) { Text(tr(R.string.text_download_a_distribution)) }
                FilledTonalButton(onClick = { downloadingPreset = true }, enabled = canCreate) {
                    Text(tr(R.string.workspace_guest_preset))
                }
                FilledTonalButton(onClick = { naming = true }, enabled = canCreate) { Text(tr(R.string.text_import_local_archive)) }
                FilledTonalButton(onClick = { chooseBundle.launch(arrayOf("*/*")) }, enabled = canCreate) {
                    Text(tr(R.string.config_import_bundle))
                }
                TextButton(onClick = { attaching = true }, enabled = !state.running && !state.importing) { Text(tr(R.string.text_link_existing_root_filesystem)) }
            }
            if (state.importing && state.rootfs.install == null) CircularProgressIndicator()
        }
    }
    if (downloading) RootfsDownloadDialog(state, controller) { downloading = false }
    if (downloadingPreset) PresetCatalogDialog(state, controller) { downloadingPreset = false }
    bundle?.let { ConfigBundleDialog(state, controller, Uri.parse(it)) { bundle = null } }
    if (naming) RootfsImportDialog(name, state.defaults.guestUsername, close = { naming = false }) { value, username, packages ->
        name = value
        importUsername = username
        importRuntimePackages = packages
        naming = false
        open.launch(arrayOf("*/*"))
    }
    if (attaching) EditDialog(tr(R.string.text_link_existing_root_filesystem), listOf(
        EditField(tr(R.string.text_distribution_name), ""),
        EditField(tr(R.string.text_root_filesystem_path), "", tr(R.string.text_linux_root_filesystem_under_data_local)),
        EditField(tr(R.string.text_linux_username), state.defaults.guestUsername,
            tr(R.string.text_use_an_existing_non_root_account_chroot_only), linkedAccount = true),
    ), { attaching = false }, confirmLabel = tr(R.string.text_connect)) { (label, path, user) ->
        controller.attachRootfs(label, path, user)
    }
}
