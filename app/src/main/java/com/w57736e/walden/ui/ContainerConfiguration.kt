package com.w57736e.walden.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.model.GuestArchitecture
import com.w57736e.walden.preset.GuestAction
import com.w57736e.walden.preset.GuestActionKind
import com.w57736e.walden.preset.GuestCommand
import com.w57736e.walden.preset.GuestFile
import com.w57736e.walden.preset.GuestLaunch
import com.w57736e.walden.preset.GuestRecipe
import com.w57736e.walden.preset.decodeRecipeRootfs
import com.w57736e.walden.tr
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class LaunchButton(val label: String, val action: GuestAction?, val primary: Boolean, val admin: Boolean = false)

internal fun launchButtons(launch: GuestLaunch, hasNonRootAccount: Boolean) = buildList {
    for (action in launch.orderedActions) add(LaunchButton(action.label, action, action.id == launch.primaryId))
    if (hasNonRootAccount && launch.showUserShell) add(LaunchButton(tr(R.string.text_open_terminal), null, false))
    if (launch.showAdminShell) add(LaunchButton(tr(R.string.workspace_admin_terminal), null, false, admin = true))
}

private enum class ConfigurationTab(val title: Int) {
    Launch(R.string.container_config_launch), Install(R.string.container_config_install)
}

@Composable
internal fun ContainerConfigurationEditor(distribution: Distribution, state: WorkspaceState, controller: WorkspaceController) {
    val configuration = distribution.configuration
    var tab by rememberSaveable(distribution.id) { mutableStateOf(ConfigurationTab.Launch) }
    val enabled = !state.running && !state.importing && state.rootfs.install?.targetId != distribution.id
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!distribution.chrootOnly) ChoiceGroup(ConfigurationTab.entries, tab, { tab = it }) { Text(tr(it.title)) }
        if (tab == ConfigurationTab.Launch || distribution.chrootOnly) {
            LaunchConfiguration(configuration.launch, distribution.hasNonRootAccount, enabled) {
                controller.saveGuestConfiguration(distribution, configuration.copy(launch = it))
            }
        } else {
            InstallationConfiguration(distribution, enabled) {
                controller.saveGuestConfiguration(distribution, configuration.copy(recipe = it))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LaunchConfiguration(launch: GuestLaunch, hasNonRootAccount: Boolean, enabled: Boolean, save: (GuestLaunch) -> Boolean) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var dragOrder by remember(launch) { mutableStateOf<List<GuestAction>?>(null) }
    val ordered = (launch.copy(actions = dragOrder ?: launch.actions)).orderedActions
    val latestLaunch by rememberUpdatedState(launch)
    val latestSave by rememberUpdatedState(save)
    fun reorder(actions: List<GuestAction>, id: String, direction: Int): List<GuestAction> {
        val index = actions.indexOfFirst { it.id == id }
        val target = index + direction
        if (index < 0 || target !in actions.indices || actions[target].id == launch.primaryId) return actions
        return actions.toMutableList().apply { add(target, removeAt(index)) }
    }
    SettingsPanel(tr(R.string.container_config_preview)) {
        val buttons = launchButtons(launch.copy(actions = dragOrder ?: launch.actions), hasNonRootAccount)
        if (buttons.isEmpty()) Text(tr(R.string.container_config_no_buttons), style = MaterialTheme.typography.bodyMedium)
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (button in buttons) {
                val colors = MaterialTheme.colorScheme
                Surface(shape = MaterialTheme.shapes.extraLarge,
                    color = if (button.primary) colors.primary else colors.secondaryContainer,
                    contentColor = if (button.primary) colors.onPrimary else colors.onSecondaryContainer) {
                    Text(button.label, Modifier.padding(horizontal = 19.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    SettingsPanel(tr(R.string.container_config_launch), action = {
        var adding by remember { mutableStateOf(false) }
        Box {
            IconButton(onClick = { adding = true }, enabled = enabled && ordered.size < 65) {
                Icon(Icons.Default.Add, tr(R.string.container_action_add))
            }
            DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
                DropdownMenuItem(text = { Text(tr(R.string.launcher_add)) }, onClick = {
                    adding = false
                    val action = GuestAction("apps-${UUID.randomUUID()}", tr(R.string.launcher_kind), GuestActionKind.Launcher, null)
                    save(launch.copy(actions = launch.actions + action,
                        primaryId = if (launch.actions.isEmpty()) action.id else launch.primaryId))
                })
                DropdownMenuItem(text = { Text(tr(R.string.launcher_custom_command)) }, onClick = {
                    adding = false
                    editing = ""
                })
            }
        }
    }) {
        if (ordered.isEmpty()) Text(tr(R.string.container_config_no_actions), style = MaterialTheme.typography.bodyMedium)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ordered.forEachIndexed { index, action -> key(action.id) {
                val primary = launch.primaryId == action.id
                val kindLabel = action.kind.label()
                val canMoveUp = index > (if (launch.primaryId == null) 0 else 1)
                val canMoveDown = !primary && index < ordered.lastIndex
                var menu by remember { mutableStateOf(false) }
                SegmentedListItem(
                    onClick = { editing = action.id }, enabled = enabled,
                    shapes = ListItemDefaults.segmentedShapes(index, ordered.size),
                    content = { Text(action.label) },
                    supportingContent = if (primary || kindLabel != action.label) ({
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (kindLabel != action.label) Text(kindLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (primary) MetadataBadge(tr(R.string.container_action_primary_badge))
                        }
                    }) else null,
                    leadingContent = if (enabled && (canMoveUp || canMoveDown)) ({
                        Icon(Icons.Default.Menu, tr(R.string.container_action_reorder),
                            Modifier.padding(8.dp).pointerInput(action.id, launch.primaryId) {
                                val threshold = 54.dp.toPx()
                                var distance = 0f
                                detectDragGestures(onDragStart = {
                                    distance = 0f
                                    dragOrder = latestLaunch.orderedActions
                                }, onDragEnd = {
                                    val current = dragOrder
                                    dragOrder = null
                                    if (current != null && current != latestLaunch.orderedActions)
                                        latestSave(latestLaunch.copy(actions = current))
                                }, onDragCancel = { dragOrder = null }) { change, amount ->
                                    change.consume()
                                    distance += amount.y
                                    if (kotlin.math.abs(distance) >= threshold) {
                                        val direction = if (distance > 0) 1 else -1
                                        dragOrder = reorder(dragOrder ?: latestLaunch.orderedActions, action.id, direction)
                                        distance -= direction * threshold
                                    }
                                }
                            })
                    }) else null,
                    trailingContent = {
                        IconButton(onClick = { menu = true }, enabled = enabled) {
                            Icon(Icons.Default.MoreVert, tr(R.string.container_actions))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            fun update(value: GuestLaunch) { menu = false; save(value) }
                            DropdownMenuItem(
                                text = { Text(tr(if (primary) R.string.container_action_clear_primary else R.string.container_action_set_primary)) },
                                onClick = { update(launch.copy(primaryId = if (primary) null else action.id)) })
                            if (canMoveUp) DropdownMenuItem(text = { Text(tr(R.string.container_action_up)) },
                                onClick = { update(launch.copy(actions = reorder(ordered, action.id, -1))) })
                            if (canMoveDown) DropdownMenuItem(text = { Text(tr(R.string.container_action_down)) },
                                onClick = { update(launch.copy(actions = reorder(ordered, action.id, 1))) })
                            DropdownMenuItem(text = { Text(tr(R.string.container_config_remove)) },
                                onClick = {
                                    update(launch.copy(actions = launch.actions.filter { it.id != action.id },
                                        primaryId = launch.primaryId.takeUnless { primary }))
                                })
                        }
                    },
                )
            } }
        }
    }
    SettingsPanel(tr(R.string.container_config_shells)) {
        if (hasNonRootAccount) ToggleRow(tr(R.string.text_open_terminal), "", launch.showUserShell) {
            if (enabled) save(launch.copy(showUserShell = it))
        }
        ToggleRow(tr(R.string.workspace_admin_terminal), "", launch.showAdminShell) {
            if (enabled) save(launch.copy(showAdminShell = it))
        }
    }
    editing?.let { id ->
        val original = launch.actions.firstOrNull { it.id == id }
        if (id.isEmpty() || original != null) ActionEditor(original, { editing = null }) { edited ->
            val actions = if (original == null) launch.actions + edited else launch.actions.map { if (it.id == id) edited else it }
            if (save(launch.copy(actions = actions, primaryId = if (launch.actions.isEmpty() || launch.primaryId == id) edited.id else launch.primaryId))) {
                editing = null
                true
            } else false
        }
    }
}

internal fun GuestActionKind.label() = when (this) {
    GuestActionKind.Launcher -> tr(R.string.launcher_kind)
    GuestActionKind.Terminal -> tr(R.string.container_action_terminal)
    GuestActionKind.Wayland -> "Wayland"
}

@Composable
private fun ActionEditor(original: GuestAction?, close: () -> Unit, save: (GuestAction) -> Boolean) {
    var label by rememberSaveable { mutableStateOf(original?.label.orEmpty()) }
    var kind by rememberSaveable { mutableStateOf(original?.kind ?: GuestActionKind.Wayland) }
    var sessionBus by rememberSaveable { mutableStateOf(original?.sessionBus ?: true) }
    var required by rememberSaveable { mutableStateOf(original?.requiredFiles.orEmpty().joinToString("\n")) }
    val command = remember { CommandDraft(original?.command) }
    ConfigurationDialog(tr(if (original == null) R.string.container_action_add else R.string.container_action_edit), close, {
        val action = GuestAction(original?.id ?: "action-${UUID.randomUUID()}", label.trim(), kind,
            if (kind == GuestActionKind.Launcher) null else command.value(), sessionBus,
            if (kind == GuestActionKind.Launcher) emptyList() else required.trimmedLines())
        save(GuestAction.decode(action.encode()))
    }) {
        Input(label, { label = it }, tr(R.string.container_action_name))
        if (kind == GuestActionKind.Launcher) {
            ToggleRow(tr(R.string.container_action_dbus), "", sessionBus) { sessionBus = it }
        } else {
            ChoiceGroup(listOf(GuestActionKind.Terminal, GuestActionKind.Wayland), kind, { kind = it }) { Text(it.label(), maxLines = 1) }
            CommandFields(command) {
                if (kind == GuestActionKind.Wayland) ToggleRow(tr(R.string.container_action_dbus), "", sessionBus) { sessionBus = it }
                Input(required, { required = it }, tr(R.string.container_action_required_files), multiline = true,
                    hint = tr(R.string.container_one_absolute_path_per_line))
            }
        }
    }
}

private enum class RecipePhase(val title: Int) {
    Prepare(R.string.container_install_prepare), Setup(R.string.container_install_setup),
    Verify(R.string.container_install_verify), Cleanup(R.string.container_install_cleanup);

    fun commands(recipe: GuestRecipe) = when (this) {
        Prepare -> recipe.prepare
        Setup -> recipe.setup
        Verify -> recipe.verify
        Cleanup -> recipe.cleanup
    }

    fun update(recipe: GuestRecipe, commands: List<GuestCommand>) = when (this) {
        Prepare -> recipe.copy(prepare = commands)
        Setup -> recipe.copy(setup = commands)
        Verify -> recipe.copy(verify = commands)
        Cleanup -> recipe.copy(cleanup = commands)
    }
}

@Composable
private fun InstallationConfiguration(distribution: Distribution, enabled: Boolean, save: (GuestRecipe?) -> Boolean) {
    val recipe = distribution.configuration.recipe
    var editingSource by rememberSaveable { mutableStateOf(false) }
    var editingPackages by rememberSaveable { mutableStateOf(false) }
    var removeRecipe by rememberSaveable { mutableStateOf(false) }
    var fileIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var phase by rememberSaveable { mutableStateOf<RecipePhase?>(null) }
    var commandIndex by rememberSaveable { mutableStateOf(-1) }
    SettingsPanel(tr(R.string.container_install_recipe)) {
        Text(tr(R.string.container_config_reset_only), style = MaterialTheme.typography.bodyMedium)
        if (recipe == null) {
            Button(onClick = { save(GuestRecipe()) }, enabled = enabled) { Text(tr(R.string.container_install_add_recipe)) }
        } else {
            val original = recipe.rootfs
            SettingAction(tr(R.string.container_install_source), original?.let { "${it.distroId} ${it.version}" }
                ?: tr(if (distribution.image == null) R.string.container_install_select_archive else R.string.container_install_original_archive)) {
                if (enabled) editingSource = true
            }
            TextButton(onClick = { removeRecipe = true }, enabled = enabled) { Text(tr(R.string.container_install_remove_recipe)) }
        }
    }
    if (recipe == null) return
    @Composable fun PhaseRows(entry: RecipePhase) {
        val commands = entry.commands(recipe)
        SettingsPanel(tr(entry.title), action = {
            IconButton(onClick = { phase = entry; commandIndex = -1 }, enabled = enabled && commands.size < 32) {
                Icon(Icons.Default.Add, tr(R.string.container_install_add_command))
            }
        }) {
            EditableRecipeRows(commands.map { it.argv.joinToString(" ") }, enabled,
                edit = { phase = entry; commandIndex = it },
                remove = { index -> save(entry.update(recipe, commands.filterIndexed { i, _ -> i != index })) },
                move = { index, offset -> save(entry.update(recipe, commands.reorder(index, offset))) })
        }
    }
    PhaseRows(RecipePhase.Prepare)
    SettingsPanel(tr(R.string.container_install_packages)) {
        SettingAction(tr(R.string.container_install_package_command), recipe.packageInstall?.argv?.joinToString(" ")
            ?: tr(R.string.container_install_configure_command)) { if (enabled) editingPackages = true }
        if (recipe.packages.isNotEmpty()) Text(recipe.packages.joinToString(", "),
            style = MaterialTheme.typography.bodyMedium)
    }
    SettingsPanel(tr(R.string.container_install_files), action = {
        IconButton(onClick = { fileIndex = -1 }, enabled = enabled && recipe.files.size < 32) {
            Icon(Icons.Default.Add, tr(R.string.container_install_add_file))
        }
    }) {
        EditableRecipeRows(recipe.files.map(GuestFile::path), enabled, edit = { fileIndex = it },
            remove = { index -> save(recipe.copy(files = recipe.files.filterIndexed { i, _ -> i != index })) },
            move = { index, offset -> save(recipe.copy(files = recipe.files.reorder(index, offset))) })
    }
    PhaseRows(RecipePhase.Setup)
    PhaseRows(RecipePhase.Verify)
    PhaseRows(RecipePhase.Cleanup)
    if (editingSource) RootfsRecipeEditor(distribution, recipe, { editingSource = false }, save)
    if (editingPackages) PackageEditor(recipe, { editingPackages = false }) {
        save(it).also { success -> if (success) editingPackages = false }
    }
    if (removeRecipe) AlertDialog(onDismissRequest = { removeRecipe = false },
        title = { Text(tr(R.string.container_install_remove_recipe)) },
        text = { Text(tr(R.string.container_install_remove_confirm)) },
        confirmButton = { Button(onClick = { if (save(null)) removeRecipe = false }) { Text(tr(R.string.container_config_remove)) } },
        dismissButton = { TextButton(onClick = { removeRecipe = false }) { Text(tr(R.string.text_cancel)) } })
    fileIndex?.let { index ->
        FileEditor(recipe.files.getOrNull(index), distribution.configuration.assetDigests, { fileIndex = null }) { file ->
            save(recipe.copy(files = recipe.files.replacing(index, file))).also { if (it) fileIndex = null }
        }
    }
    phase?.let { entry ->
        val commands = entry.commands(recipe)
        val draft = remember { CommandDraft(commands.getOrNull(commandIndex)) }
        ConfigurationDialog(tr(entry.title), { phase = null }, {
            val command = draft.value()
            save(entry.update(recipe, commands.replacing(commandIndex, command))).also { if (it) phase = null }
        }) { CommandFields(draft) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun EditableRecipeRows(items: List<String>, enabled: Boolean, edit: (Int) -> Unit, remove: (Int) -> Unit,
                               move: (Int, Int) -> Unit) {
    if (items.isEmpty()) Text(tr(R.string.container_install_no_steps), style = MaterialTheme.typography.bodySmall)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        items.forEachIndexed { index, title ->
            var menu by remember(title) { mutableStateOf(false) }
            SegmentedListItem(onClick = { edit(index) }, enabled = enabled,
                shapes = ListItemDefaults.segmentedShapes(index, items.size),
                content = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                trailingContent = {
                    IconButton(onClick = { menu = true }, enabled = enabled) {
                        Icon(Icons.Default.MoreVert, tr(R.string.container_actions))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        if (index > 0) DropdownMenuItem(text = { Text(tr(R.string.container_action_up)) },
                            onClick = { menu = false; move(index, -1) })
                        if (index < items.lastIndex) DropdownMenuItem(text = { Text(tr(R.string.container_action_down)) },
                            onClick = { menu = false; move(index, 1) })
                        DropdownMenuItem(text = { Text(tr(R.string.container_config_remove)) },
                            onClick = { menu = false; remove(index) })
                    }
                })
        }
    }
}

@Composable
private fun RootfsRecipeEditor(distribution: Distribution, recipe: GuestRecipe, close: () -> Unit, save: (GuestRecipe) -> Boolean) {
    val source = recipe.rootfs
    val fields = remember(source, distribution.id) {
        listOf(EditField(tr(R.string.text_distribution), source?.distroId ?: distribution.release?.id.orEmpty()),
            EditField(tr(R.string.text_version), source?.version.orEmpty()),
            EditField(tr(R.string.container_install_url), source?.url.orEmpty()),
            EditField("SHA-256", source?.digest.orEmpty()),
            EditField(tr(R.string.container_install_size), source?.size?.toString().orEmpty(), numeric = true),
            EditField(tr(R.string.container_install_redirects), source?.hosts.orEmpty().joinToString("\n"), tr(R.string.container_one_entry_per_line), multiline = true))
    }
    EditDialog(tr(R.string.container_install_source), fields, close) { values ->
        val rootfs = if (values[2].isBlank()) null else {
            val (distro, version, url, sha, size) = values
            val sourceJson = JSONObject().put("source", distro.trim()).put("version", version.trim())
                .put("architecture", (recipe.rootfs?.architecture ?: distribution.architecture ?: GuestArchitecture.host).nameOnLinux)
                .put("url", url.trim()).put("sha256", sha.trim().lowercase())
                .put("size", size.trim().toLong()).put("redirectHosts", JSONArray(values[5].trimmedLines()))
            decodeRecipeRootfs(sourceJson, distribution.name)
        }
        check(save(recipe.copy(rootfs = rootfs))) { tr(R.string.container_config_invalid) }
    }
}

@Composable
private fun PackageEditor(recipe: GuestRecipe, close: () -> Unit, save: (GuestRecipe) -> Boolean) {
    var packages by rememberSaveable { mutableStateOf(recipe.packages.joinToString("\n")) }
    var useCommand by rememberSaveable { mutableStateOf(recipe.packageInstall != null || recipe.packages.isNotEmpty()) }
    val command = remember { CommandDraft(recipe.packageInstall) }
    ConfigurationDialog(tr(R.string.container_install_packages), close, {
        val updated = recipe.copy(packages = if (useCommand) packages.trimmedLines() else emptyList(),
            packageInstall = if (useCommand) command.value() else null)
        GuestRecipe.decode(updated.encode(), "")
        save(updated)
    }) {
        ToggleRow(tr(R.string.container_install_package_command), "", useCommand) { useCommand = it }
        if (useCommand) {
            Input(packages, { packages = it }, tr(R.string.container_install_one_package), multiline = true, hint = tr(R.string.container_one_entry_per_line))
            CommandFields(command)
        }
    }
}

@Composable
private fun FileEditor(original: GuestFile?, assets: Map<String, String>?, close: () -> Unit, save: (GuestFile) -> Boolean) {
    var path by rememberSaveable { mutableStateOf(original?.path.orEmpty()) }
    var text by rememberSaveable { mutableStateOf(original?.text.orEmpty()) }
    var asset by rememberSaveable { mutableStateOf(original?.asset.orEmpty()) }
    var useAsset by rememberSaveable { mutableStateOf(original?.asset != null) }
    var replace by rememberSaveable { mutableStateOf(original?.replace ?: false) }
    ConfigurationDialog(tr(R.string.container_install_file), close, {
        save(GuestFile.decode(GuestFile(path.trim(), text.takeUnless { useAsset }, asset.trim().takeIf { useAsset }, replace).encode(),
            relativeAssets = assets != null))
    }) {
        Input(path, { path = it }, tr(R.string.container_install_file_path))
        ChoiceGroup(listOf(false, true), useAsset, { useAsset = it }) {
            Text(tr(if (!it) R.string.container_install_inline_file else if (assets == null)
                R.string.container_install_bundled_file else R.string.config_saved_asset), maxLines = 1)
        }
        if (useAsset) Input(asset, { asset = it }, tr(if (assets == null) R.string.container_install_bundled_file else R.string.config_saved_asset))
        else Input(text, { text = it }, tr(R.string.container_install_file_contents), multiline = true)
        ToggleRow(tr(R.string.container_install_overwrite), "", replace) { replace = it }
    }
}

private class CommandDraft(command: GuestCommand?) {
    var program by mutableStateOf(command?.argv?.firstOrNull().orEmpty())
    var directory by mutableStateOf(command?.workingDirectory ?: "/")
    val arguments = mutableStateListOf<String>().apply { addAll(command?.argv?.drop(1).orEmpty()) }
    val environment = mutableStateListOf<Pair<String, String>>().apply {
        addAll(command?.environment?.entries.orEmpty().map { it.key to it.value })
    }

    fun value(): GuestCommand {
        val variables = environment.associate { (name, value) -> name.trim() to value }
        require(variables.size == environment.size) { tr(R.string.container_action_duplicate_variable) }
        return GuestCommand.decode(GuestCommand(listOf(program.trim()) + arguments,
            variables, directory.trim().ifEmpty { "/" }).encode())
    }
}

@Composable
private fun CommandFields(draft: CommandDraft, advancedFields: @Composable () -> Unit = {}) {
    var advanced by rememberSaveable { mutableStateOf(false) }
    Input(draft.program, { draft.program = it }, tr(R.string.container_action_program))
    for (index in draft.arguments.indices) {
        Input(draft.arguments[index], { draft.arguments[index] = it }, tr(R.string.container_action_argument, index + 1),
            multiline = draft.arguments[index].contains('\n'), remove = { draft.arguments.removeAt(index) })
    }
    TextButton(onClick = { draft.arguments.add("") }, enabled = draft.arguments.size < 63) {
        Icon(Icons.Default.Add, null)
        Text(tr(R.string.container_action_add_argument), Modifier.padding(start = 6.dp))
    }
    TextButton(onClick = { advanced = !advanced }) {
        Icon(Icons.Default.ArrowDropDown, null)
        Text(tr(R.string.container_action_advanced))
    }
    if (advanced) {
        Input(draft.directory, { draft.directory = it }, tr(R.string.desktop_preset_directory))
        for (index in draft.environment.indices) {
            val (name, value) = draft.environment[index]
            Input(name, { draft.environment[index] = it to value }, tr(R.string.container_action_variable),
                remove = { draft.environment.removeAt(index) })
            Input(value, { draft.environment[index] = name to it }, tr(R.string.container_action_value), multiline = value.contains('\n'))
        }
        TextButton(onClick = { draft.environment.add("" to "") }, enabled = draft.environment.size < 64) {
            Icon(Icons.Default.Add, null)
            Text(tr(R.string.container_action_add_variable), Modifier.padding(start = 6.dp))
        }
        advancedFields()
    }
}

@Composable
private fun Input(value: String, change: (String) -> Unit, label: String, multiline: Boolean = false, hint: String? = null, remove: (() -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SettingsField(value, change, Modifier.weight(1f), label = { Text(label) },
            supportingText = hint?.let { { Text(it) } },
            singleLine = !multiline, minLines = if (multiline) 3 else 1, maxLines = if (multiline) 8 else 1)
        if (remove != null) IconButton(onClick = remove) {
            Icon(Icons.Default.Clear, tr(R.string.container_config_remove))
        }
    }
}

@Composable
private fun ConfigurationDialog(title: String, close: () -> Unit, save: () -> Boolean, fields: @Composable () -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            fields()
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = {
        Button(onClick = {
            runCatching(save).onSuccess {
                if (!it) error = tr(R.string.container_config_invalid)
            }.onFailure { error = it.localizedMessage ?: tr(R.string.container_config_invalid) }
        }) { Text(tr(R.string.text_save)) }
    }, dismissButton = { TextButton(onClick = close) { Text(tr(R.string.text_cancel)) } })
}

private fun String.trimmedLines() = lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
private fun <T> List<T>.replacing(index: Int, value: T) = if (index < 0) this + value else toMutableList().apply { set(index, value) }
private fun <T> List<T>.reorder(index: Int, offset: Int) = toMutableList().apply { add(index + offset, removeAt(index)) }
