package com.w57736e.walden.ui

import com.w57736e.walden.R
import com.w57736e.walden.tr

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.model.GuestArchitecture
import com.w57736e.walden.model.RuntimeMode
import com.w57736e.walden.model.defaultGuestUsername
import com.w57736e.walden.model.validGuestUsername
import com.w57736e.walden.store.RootfsSource
import com.w57736e.walden.preset.RuntimePackages
import com.w57736e.walden.terminal.TerminalBuffer
import com.w57736e.walden.terminal.TerminalPane
import com.w57736e.walden.terminal.TerminalProgress

@Composable
internal fun RootfsDownloadDialog(state: WorkspaceState, controller: WorkspaceController, close: () -> Unit) {
    var source by rememberSaveable {
        mutableStateOf(if (GuestArchitecture.host.bits == 2) RootfsSource.Fedora else RootfsSource.Alpine)
    }
    var selectedVersion by remember(source) { mutableStateOf<String?>(null) }
    var runtime by rememberSaveable { mutableStateOf(state.defaults.runtime.takeUnless { it == RuntimeMode.Auto } ?: RuntimeMode.PRoot) }
    var dropPrivileges by rememberSaveable { mutableStateOf(true) }
    var username by rememberSaveable { mutableStateOf(state.defaults.guestUsername.ifEmpty { defaultGuestUsername }) }
    var runtimePackages by rememberSaveable { mutableStateOf(true) }
    val support = RuntimePackages.forDistribution(source.id)
    val listing = state.rootfs
    val versions = listing.releases[source].orEmpty()
    val selected = versions.firstOrNull { it.version == selectedVersion } ?: versions.firstOrNull()
    LaunchedEffect(source) { controller.rootfsCatalog(source) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr(R.string.text_download_a_distribution)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                Text(tr(R.string.text_arch_minimal_root_filesystem, GuestArchitecture.host.nameOnLinux),
                    style = MaterialTheme.typography.bodySmall)
                RuntimePicker(runtime) { runtime = it }
                InstallAccountFields(dropPrivileges, { dropPrivileges = it }, username, { username = it })
                if (support != null) RuntimePackagesOption(runtimePackages) { runtimePackages = it }
            }
        },
        confirmButton = {
            Button(onClick = {
                if (selected != null && controller.downloadRootfs(selected, null, runtime, username.takeIf { dropPrivileges }.orEmpty(),
                        runtimePackages))
                    close()
            }, enabled = selected != null && (!dropPrivileges || validGuestUsername(username)) &&
                !state.importing && !state.running && listing.install == null) {
                Text(tr(R.string.text_download_and_install))
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.workspace_close)) } },
    )
}

@Composable
internal fun RuntimePackagesOption(value: Boolean, update: (Boolean) -> Unit) {
    ToggleRow(tr(R.string.workspace_install_runtime_packages), tr(R.string.workspace_runtime_packages_desc), value, onChange = update)
}

@Composable
internal fun InstallAccountFields(enabled: Boolean, updateEnabled: (Boolean) -> Unit,
    username: String, updateUsername: (String) -> Unit) {
    ToggleRow(tr(R.string.guest_install_account), tr(R.string.guest_install_account_detail), enabled, onChange = updateEnabled)
    if (enabled) GuestUsernameField(username, updateUsername)
}

@Composable
internal fun RootfsImportDialog(initialName: String, defaultUsername: String, close: () -> Unit, choose: (String, String, Boolean) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    var runtimePackages by rememberSaveable { mutableStateOf(true) }
    var dropPrivileges by rememberSaveable { mutableStateOf(true) }
    var username by rememberSaveable { mutableStateOf(defaultUsername.ifEmpty { defaultGuestUsername }) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr(R.string.text_import_distribution)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(tr(R.string.text_distribution_name)) })
                InstallAccountFields(dropPrivileges, { dropPrivileges = it }, username, { username = it })
                RuntimePackagesOption(runtimePackages) { runtimePackages = it }
            }
        },
        confirmButton = {
            Button(onClick = { choose(name.trim(), username.takeIf { dropPrivileges }.orEmpty(), runtimePackages) },
                enabled = name.trim().length in 1..80 && (!dropPrivileges || validGuestUsername(username))) {
                Text(tr(R.string.text_choose_tar))
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.text_cancel)) } },
    )
}

@Composable
internal fun RootfsOperationDialog(state: WorkspaceState, controller: WorkspaceController) {
    val listing = state.rootfs
    val plan = listing.install?.takeIf { listing.installVisible } ?: return
    val terminal = listing.installTerminal ?: return
    val busy = state.importing
    val showGuestLog = listing.installStep?.showsGuestLog == true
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
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (busy) {
                    val progress = listing.progress
                    if (progress != null) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                    else TerminalProgress(terminal, indeterminateWhenIdle = true)
                }
                listing.installStep?.let { step ->
                    Text("[${step.number}/${step.total}] ${step.label}", style = MaterialTheme.typography.bodyMedium)
                }
                if (!busy) Text(
                    tr(when {
                        !listing.installFailed -> R.string.workspace_install_paused
                        showGuestLog -> R.string.workspace_install_failed_log
                        else -> R.string.workspace_install_failed
                    }),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (listing.installFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (showGuestLog) {
                    var logExpanded by rememberSaveable(plan.generation) { mutableStateOf(false) }
                    InstallLogCard(terminal, terminalHeight, logExpanded) { logExpanded = !logExpanded }
                } else if (listing.installFailed && !busy) {
                    listing.installError?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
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

@Composable
private fun InstallLogCard(terminal: TerminalBuffer, height: Dp, expanded: Boolean, toggle: () -> Unit) {
    val transition = updateTransition(expanded, label = "Installation log")
    val palette = LocalTerminalPalette.current
    val revision by terminal.revision.collectAsState()
    val override = remember(terminal, revision) { terminal.viewportBackground(inferFromAlternateScreen = false) }
    val background = Color(if (override == 0) palette.background else override)
    val foreground = when {
        override == 0 -> Color(palette.foreground)
        background.luminance() > .42f -> Color.Black
        else -> Color.White
    }
    val collapsedInk = MaterialTheme.colorScheme.onSurfaceVariant
    val fill by transition.animateColor(label = "Log background") {
        if (it) background else background.copy(alpha = 0f)
    }
    val ink by transition.animateColor(label = "Log foreground") { if (it) foreground else collapsedInk }
    val arrow by transition.animateFloat(label = "Log arrow") { if (it) 180f else 0f }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fullWidth = maxWidth
        val width by transition.animateDp(label = "Log width") { if (it) fullWidth else minOf(fullWidth, 116.dp) }
        Surface(Modifier.width(width), shape = MaterialTheme.shapes.large, color = fill, contentColor = ink) {
            Column {
                Row(
                    Modifier.fillMaxWidth().minimumInteractiveComponentSize().heightIn(min = 32.dp).semantics {
                        stateDescription = tr(if (expanded) R.string.install_log_expanded else R.string.install_log_collapsed)
                    }.clickable(role = Role.Button, onClick = toggle).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(18.dp).rotate(arrow))
                    Text(tr(R.string.install_guest_log), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                }
                transition.AnimatedVisibility(
                    visible = { it },
                    enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                    exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
                ) {
                    // Keep the read-only terminal grid stable while the card reveals it horizontally.
                    Box(Modifier.wrapContentWidth(Alignment.Start, unbounded = true).width(fullWidth)) {
                        TerminalPane(terminal, height, showProgress = false, roundCorners = false, contentPadding = 2.dp)
                    }
                }
            }
        }
    }
}
