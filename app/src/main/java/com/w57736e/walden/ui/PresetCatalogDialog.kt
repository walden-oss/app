package com.w57736e.walden.ui

import android.text.format.Formatter
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.model.RuntimeMode
import com.w57736e.walden.model.defaultGuestUsername
import com.w57736e.walden.model.validGuestUsername
import com.w57736e.walden.preset.CatalogConfig
import com.w57736e.walden.preset.GuestAction
import com.w57736e.walden.preset.GuestActionKind
import com.w57736e.walden.preset.GuestRecipe
import com.w57736e.walden.preset.PreparedConfig
import com.w57736e.walden.preset.GuestPreset
import com.w57736e.walden.preset.RuntimePackages
import com.w57736e.walden.store.RootfsSource
import kotlinx.coroutines.CancellationException
import com.w57736e.walden.tr

private enum class PresetSource(val title: Int) {
    BuiltIn(R.string.preset_built_in), Repository(R.string.preset_repository)
}

private data class PresetEntry(
    val id: String,
    val name: String,
    val rootfs: String,
    val primary: GuestAction?,
    val otherActions: List<GuestAction> = emptyList(),
    val builtin: GuestPreset? = null,
    val summary: String = "",
    val catalog: CatalogConfig? = null,
    val recipe: GuestRecipe? = builtin?.configuration?.recipe,
) {
    fun matches(query: String) = sequenceOf(name, rootfs)
        .plus(sequenceOf(summary))
        .plus((listOfNotNull(primary) + otherActions).asSequence().flatMap { sequenceOf(it.label, it.program, it.kind.label()) })
        .any { it.contains(query, ignoreCase = true) }
}

private val GuestAction.program get() = command?.argv?.first()?.substringAfterLast('/') ?: label

private fun GuestPreset.toCatalogEntry(): PresetEntry {
    val launch = configuration.launch
    val image = rootfs
    val distro = RootfsSource.entries.firstOrNull { it.id == image.distroId }?.label ?: image.distroId
    return PresetEntry(id, name, "$distro ${image.version}", launch.actions.firstOrNull { it.id == launch.primaryId },
        launch.orderedActions.filterNot { it.id == launch.primaryId }, this)
}

private fun CatalogConfig.toCatalogEntry() =
    PresetEntry(id, name, base, null, summary = summary, catalog = this)

private fun PresetEntry.withConfig(config: PreparedConfig): PresetEntry {
    val launch = config.manifest.configuration.launch
    return copy(primary = launch.actions.firstOrNull { it.id == launch.primaryId },
        otherActions = launch.orderedActions.filterNot { it.id == launch.primaryId },
        recipe = config.manifest.configuration.recipe)
}

private suspend fun <T> catalogResult(load: suspend () -> T): Result<T> = try {
    Result.success(load())
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    Result.failure(error)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PresetCatalogDialog(state: WorkspaceState, controller: WorkspaceController, close: () -> Unit) {
    val builtins = remember(controller) { controller.guestPresets.getOrDefault(emptyList()).map(GuestPreset::toCatalogEntry) }
    var source by rememberSaveable { mutableStateOf(PresetSource.BuiltIn) }
    var query by rememberSaveable { mutableStateOf("") }
    var bundledId by rememberSaveable { mutableStateOf<String?>(null) }
    var repositoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var detailOpen by rememberSaveable { mutableStateOf(false) }
    var runtime by rememberSaveable { mutableStateOf(state.defaults.runtime.takeUnless { it == RuntimeMode.Auto } ?: RuntimeMode.PRoot) }
    var dropPrivileges by rememberSaveable { mutableStateOf(true) }
    var runtimePackages by rememberSaveable { mutableStateOf(true) }
    var username by rememberSaveable { mutableStateOf(state.defaults.guestUsername.ifEmpty { defaultGuestUsername }) }

    val repository = source == PresetSource.Repository
    var refresh by rememberSaveable { mutableStateOf(0) }
    var review by rememberSaveable { mutableStateOf(false) }
    val index by produceState<Result<List<CatalogConfig>>?>(null, source, refresh) {
        if (repository) {
            value = null
            value = catalogResult { controller.catalogConfigs() }
        }
    }
    val entries = if (repository) remember(index, query) {
        index?.getOrNull().orEmpty().map(CatalogConfig::toCatalogEntry).filter { it.matches(query.trim()) }
    } else builtins
    val selectionId = if (repository) repositoryId else bundledId
    val selected = entries.firstOrNull { it.id == selectionId } ?: entries.firstOrNull()
    val wide = LocalConfiguration.current.screenWidthDp >= 760
    val showCompactDetail = !wide && detailOpen && selected != null
    val showingDetails = wide || showCompactDetail
    val loadingEntry = selected?.catalog?.takeIf { showingDetails }
    val detail by produceState<Pair<CatalogConfig, Result<PreparedConfig>>?>(null, loadingEntry, refresh) {
        value = null
        if (loadingEntry != null) value = loadingEntry to catalogResult { controller.catalogConfig(loadingEntry) }
    }
    val resolved = detail?.takeIf { it.first == loadingEntry }?.second
    val prepared = resolved?.getOrNull()
    if (review && prepared != null) {
        ConfigInstallDialog(state, controller, prepared, close = { review = false }, installed = close)
        return
    }
    val dismiss = { if (showCompactDetail) detailOpen = false else close() }
    val browserScroll = rememberLazyListState()
    val motion = MaterialTheme.motionScheme
    val end = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val browse: @Composable (Modifier) -> Unit = { modifier ->
        PresetBrowser(entries, selected, repository, query, { query = it }, modifier, browserScroll,
            loading = repository && index == null,
            emptyMessage = (if (repository) index?.exceptionOrNull() else controller.guestPresets.exceptionOrNull())?.localizedMessage) { item ->
            if (repository) repositoryId = item.id else bundledId = item.id
            detailOpen = true
        }
    }
    val details: @Composable (Modifier) -> Unit = { modifier ->
        selected?.let { item ->
            key(item.id) {
                Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PresetDetails(prepared?.let(item::withConfig) ?: item)
                    if (item.catalog != null && prepared == null) {
                        val error = resolved?.exceptionOrNull()
                        if (error == null) CircularProgressIndicator(Modifier.padding(12.dp))
                        else Text(error.localizedMessage ?: tr(R.string.config_catalog_error), Modifier.padding(8.dp))
                    }
                    if (item.builtin != null) SettingsPanel(tr(R.string.preset_install_options)) {
                        RuntimePicker(runtime) { runtime = it }
                        InstallAccountFields(dropPrivileges, { dropPrivileges = it }, username, { username = it })
                        if (RuntimePackages.forDistribution(item.builtin.rootfs.distroId) != null)
                            RuntimePackagesOption(runtimePackages) { runtimePackages = it }
                    }
                }
            }
        }
    }

    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 920.dp).fillMaxWidth(.94f).fillMaxHeight(if (wide) .92f else .88f),
            color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showCompactDetail) IconButton(onClick = { detailOpen = false }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, tr(R.string.preset_back_to_list))
                    }
                    Text(tr(R.string.workspace_guest_preset), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    if (repository) IconButton(onClick = { refresh++ }) {
                        Icon(Icons.Default.Refresh, tr(R.string.config_catalog_refresh))
                    }
                    IconButton(onClick = close) { Icon(Icons.Default.Close, tr(R.string.workspace_close)) }
                }

                val chooseSource: @Composable () -> Unit = {
                    ChoiceGroup(PresetSource.entries, source, { source = it; detailOpen = false }) { Text(tr(it.title)) }
                }
                if (wide) Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.width(296.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        chooseSource()
                        browse(Modifier.weight(1f))
                    }
                    details(Modifier.weight(1f).fillMaxHeight())
                } else AnimatedContent(showCompactDetail, Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                    transitionSpec = {
                        workspacePageMotion(motion, if (targetState) end else -end, travel = .12f)
                    }, label = "Preset details") { showDetail ->
                    if (showDetail) details(Modifier.fillMaxSize())
                    else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        chooseSource()
                        browse(Modifier.weight(1f))
                    }
                }

                val preset = selected?.builtin
                if (showingDetails && prepared != null) {
                    Button(onClick = { review = true }, modifier = Modifier.align(Alignment.End),
                        enabled = !state.running && !state.importing && state.rootfs.install == null) {
                        Text(tr(R.string.config_review_install))
                    }
                } else if (showingDetails && preset != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Button(onClick = {
                            if (controller.downloadRootfs(preset.rootfs, preset, runtime, username.takeIf { dropPrivileges }.orEmpty(),
                                    runtimePackages))
                                close()
                        }, enabled = !state.running && !state.importing && state.rootfs.install == null &&
                            (!dropPrivileges || validGuestUsername(username))) { Text(tr(R.string.text_download_and_install)) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PresetBrowser(entries: List<PresetEntry>, selection: PresetEntry?, repository: Boolean,
    query: String, updateQuery: (String) -> Unit, modifier: Modifier, scroll: LazyListState, loading: Boolean,
    emptyMessage: String?, choose: (PresetEntry) -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(9.dp)) {
        if (repository) {
            val colors = MaterialTheme.colorScheme
            val focus = LocalFocusManager.current
            TextField(query, updateQuery, Modifier.fillMaxWidth(), singleLine = true, shape = MaterialTheme.shapes.extraLarge,
                placeholder = { Text(tr(R.string.preset_search)) }, leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = if (query.isNotEmpty()) ({
                    IconButton(onClick = { updateQuery("") }) { Icon(Icons.Default.Close, tr(R.string.appearance_clear_search)) }
                }) else null,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = colors.surfaceContainerHighest,
                    unfocusedContainerColor = colors.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        }
        if (loading) CircularProgressIndicator(Modifier.padding(12.dp))
        else if (entries.isEmpty()) Text(emptyMessage ?: tr(if (repository) R.string.preset_no_matches else R.string.preset_no_builtins),
            Modifier.padding(8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.selectableGroup(), state = scroll, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(entries, key = { _, item -> item.id }) { index, item ->
                val active = item.id == selection?.id
                SegmentedListItem(selected = active, onClick = { choose(item) }, modifier = Modifier.fillMaxWidth(),
                    shapes = ListItemDefaults.segmentedShapes(index, entries.size),
                    leadingContent = { PresetGlyph(item.primary?.kind, Modifier.size(40.dp)) },
                    trailingContent = { Icon(if (active) Icons.Default.Check else Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                    content = { Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(item.rootfs, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
    }
}

@Composable
private fun PresetDetails(item: PresetEntry) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), color = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
        shape = MaterialTheme.shapes.extraLarge) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                PresetGlyph(item.primary?.kind, Modifier.size(52.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.name, style = MaterialTheme.typography.titleLarge)
                    Text(item.rootfs, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (item.summary.isNotEmpty()) Text(item.summary, style = MaterialTheme.typography.bodyMedium)
            item.primary?.let { action ->
                Text(tr(R.string.preset_primary_action), style = MaterialTheme.typography.labelMedium)
                PresetActionPreview(action)
            }
            if (item.otherActions.isNotEmpty()) {
                Text(tr(if (item.primary == null) R.string.container_config_launch else R.string.preset_other_actions),
                    style = MaterialTheme.typography.labelMedium)
                for (action in item.otherActions) PresetActionPreview(action)
            }
        }
    }

    val recipe = item.recipe ?: return
    val context = LocalContext.current
    SettingsPanel(tr(R.string.preset_install_summary)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            recipe.rootfs?.size?.let { size ->
                PresetFact(tr(R.string.preset_base_image), Formatter.formatShortFileSize(context, size))
            }
            if (recipe.packages.isNotEmpty()) PresetFact(tr(R.string.container_install_packages), recipe.packages.size.toString())
            if (recipe.files.isNotEmpty()) PresetFact(tr(R.string.container_install_files), recipe.files.size.toString())
            if (recipe.steps > 0) PresetFact(tr(R.string.preset_provision_steps), recipe.steps.toString())
        }
    }
}

@Composable
private fun PresetActionPreview(action: GuestAction) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!action.label.equals(action.program, ignoreCase = true)) Text(action.label, style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.align(Alignment.CenterVertically))
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = MaterialTheme.shapes.small,
            modifier = Modifier.align(Alignment.CenterVertically)) {
            Text(action.program, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge)
        }
        Text(action.kind.label(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.align(Alignment.CenterVertically))
    }
}

@Composable
private fun PresetFact(label: String, value: String) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(value, style = MaterialTheme.typography.titleMedium)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PresetGlyph(kind: GuestActionKind?, modifier: Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            SettingGlyph(if (kind == GuestActionKind.Wayland) SettingSection.Display else SettingSection.Linux, Modifier.size(23.dp))
        }
    }
}
