package com.w57736e.walden.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.model.RuntimeMode
import com.w57736e.walden.model.defaultGuestUsername
import com.w57736e.walden.model.validGuestUsername
import com.w57736e.walden.preset.GuestRecipe
import com.w57736e.walden.preset.GuestCommand
import com.w57736e.walden.preset.PreparedConfig
import com.w57736e.walden.preset.RuntimePackages
import com.w57736e.walden.tr

@Composable
internal fun ConfigBundleDialog(state: WorkspaceState, controller: WorkspaceController, uri: Uri, close: () -> Unit) {
    val result by produceState<Result<PreparedConfig>?>(null, uri) {
        value = null
        value = try {
            Result.success(controller.readConfigBundle(uri))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    val config = result?.getOrNull()
    if (config != null) {
        ConfigInstallDialog(state, controller, config, close, close)
    } else {
        Dialog(onDismissRequest = close) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val error = result?.exceptionOrNull()
                    if (error == null) CircularProgressIndicator()
                    else Text(error.localizedMessage ?: tr(R.string.container_config_invalid))
                    TextButton(onClick = close) { Text(tr(R.string.workspace_close)) }
                }
            }
        }
    }
}

@Composable
internal fun ConfigInstallDialog(state: WorkspaceState, controller: WorkspaceController, config: PreparedConfig,
    close: () -> Unit, installed: () -> Unit) {
    val manifest = config.manifest
    val recipe = manifest.configuration.recipe
    val rootfs = recipe?.rootfs
    val supportsRuntimePackages = rootfs == null || RuntimePackages.forDistribution(rootfs.distroId) != null
    var runtime by rememberSaveable { mutableStateOf(state.defaults.runtime.takeUnless { it == RuntimeMode.Auto } ?: RuntimeMode.PRoot) }
    var username by rememberSaveable { mutableStateOf(state.defaults.guestUsername.ifEmpty { defaultGuestUsername }) }
    var dropPrivileges by rememberSaveable { mutableStateOf(true) }
    var packages by rememberSaveable { mutableStateOf(true) }
    var archive by rememberSaveable { mutableStateOf<String?>(null) }
    val chooseArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) archive = uri.toString()
    }
    val scrollHeight = (LocalConfiguration.current.screenHeightDp * .62f).dp
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 620.dp).fillMaxWidth(.93f), shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(manifest.name, style = MaterialTheme.typography.headlineSmall)
                Column(Modifier.heightIn(max = scrollHeight).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (manifest.summary.isNotEmpty()) Text(manifest.summary, style = MaterialTheme.typography.bodyMedium)
                    SettingsPanel(tr(R.string.preset_base_image)) {
                        if (archive == null) {
                            Text(rootfs?.let { "${it.distroId} ${it.version} (${it.architecture.nameOnLinux})" }
                                ?: tr(R.string.config_local_rootfs_required))
                            rootfs?.url?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        } else Text(tr(R.string.config_local_rootfs_selected))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { chooseArchive.launch(arrayOf("*/*")) }) {
                                Text(tr(R.string.config_select_rootfs))
                            }
                            if (archive != null && rootfs != null) TextButton(onClick = { archive = null }) {
                                Text(tr(R.string.config_download_rootfs))
                            }
                        }
                    }
                    val actions = manifest.configuration.launch.orderedActions
                    if (actions.isNotEmpty()) SettingsPanel(tr(R.string.container_config_launch)) {
                        for (action in actions) Text(listOfNotNull(action.label, action.command?.argv?.joinToString(" ")).joinToString("  "),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (recipe != null) ConfigInstallPlan(recipe)
                    SettingsPanel(tr(R.string.preset_install_options)) {
                        RuntimePicker(runtime) { runtime = it }
                        InstallAccountFields(dropPrivileges, { dropPrivileges = it }, username, { username = it })
                        if (supportsRuntimePackages) {
                            RuntimePackagesOption(packages) { packages = it }
                        }
                    }
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = close) { Text(tr(R.string.text_cancel)) }
                    Button(onClick = {
                        if (controller.installConfig(config, archive?.let(Uri::parse), runtime,
                                username.takeIf { dropPrivileges }.orEmpty(), packages && supportsRuntimePackages)) installed()
                    }, enabled = (archive != null || rootfs != null) && (!dropPrivileges || validGuestUsername(username)) &&
                        !state.running && !state.importing && state.rootfs.install == null) {
                        Text(tr(if (archive == null) R.string.text_download_and_install else R.string.config_install))
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfigInstallPlan(recipe: GuestRecipe) {
    if (recipe.steps == 0) return
    SettingsPanel(tr(R.string.preset_install_summary)) {
        ConfigCommands(R.string.container_install_prepare, recipe.prepare)
        ConfigCommands(R.string.container_install_packages, listOfNotNull(recipe.packageCommand))
        if (recipe.files.isNotEmpty()) {
            Text(tr(R.string.container_install_files), style = MaterialTheme.typography.labelLarge)
            for (file in recipe.files) Text(file.path + if (file.replace) " (${tr(R.string.container_install_overwrite)})" else "",
                style = MaterialTheme.typography.bodySmall)
        }
        ConfigCommands(R.string.container_install_setup, recipe.setup)
        ConfigCommands(R.string.container_install_verify, recipe.verify)
        ConfigCommands(R.string.container_install_cleanup, recipe.cleanup)
    }
}

@Composable
private fun ConfigCommands(title: Int, commands: List<GuestCommand>) {
    if (commands.isEmpty()) return
    Text(tr(title), style = MaterialTheme.typography.labelLarge)
    for (command in commands) Text(command.argv.joinToString(" "), style = MaterialTheme.typography.bodySmall)
}
