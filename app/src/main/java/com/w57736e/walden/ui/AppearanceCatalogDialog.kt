package com.w57736e.walden.ui

import android.graphics.Typeface
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import com.w57736e.walden.R
import com.w57736e.walden.model.Appearance
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.appearance.OnlinePalette
import com.w57736e.walden.model.TerminalPalette
import com.w57736e.walden.tr
import java.text.NumberFormat

@Composable
internal fun AppearanceDialog(title: String, close: () -> Unit, actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 720.dp).fillMaxWidth(.92f).fillMaxHeight(.86f),
            shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    IconButton(onClick = close) { Icon(Icons.Default.Close, tr(R.string.appearance_close)) }
                }
                content()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically) { actions() }
            }
        }
    }
}

private data class CatalogResult<T>(val items: List<T> = emptyList(), val loading: Boolean = true, val error: String? = null)

@Composable
private fun <T> remoteCatalog(revision: Int, load: suspend (Boolean) -> List<T>): CatalogResult<T> {
    var state by remember { mutableStateOf(CatalogResult<T>()) }
    LaunchedEffect(revision) {
        state = state.copy(loading = true, error = null)
        state = try {
            CatalogResult(load(revision > 0), loading = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            state.copy(loading = false, error = error.localizedMessage ?: tr(R.string.appearance_catalog_invalid))
        }
    }
    return state
}

@Composable
internal fun NerdFontDialog(state: WorkspaceState, controller: WorkspaceController, close: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var refresh by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val catalog = remoteCatalog(refresh, controller::onlineFonts)
    val font = catalog.items.firstOrNull { it.family == selected }
    val installed = state.fonts.firstOrNull { it.id == font?.digest }
    val previewFace = remember(installed?.file) {
        installed?.file?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
    }
    AppearanceDialog(tr(R.string.font_download_nerd), close, actions = {
        Button(onClick = {
            if (installed != null) controller.saveAppearance(state.appearance.withTerminalFont(installed.id))
            else font?.let(controller::downloadFont)
        }, enabled = font != null && state.fontProgress == null &&
            state.appearance.terminalFonts.size < Appearance.MaxTerminalFonts &&
            (installed == null || installed.id !in state.appearance.terminalFonts)) {
            Text(tr(if (installed == null) R.string.appearance_download else R.string.appearance_use_font))
        }
    }) {
        SearchCatalog(query, { query = it }, catalog.loading) { refresh++ }
        val queryValue = query.trim()
        val shown = remember(catalog.items, queryValue) {
            catalog.items.filter { it.label.contains(queryValue, ignoreCase = true) ||
                it.family.contains(queryValue, ignoreCase = true) }
        }
        CatalogList(catalog, shown, { it.family }, selected, { it.label }, { entry ->
            val size = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(entry.size / 1048576.0)
            listOf(entry.version.takeUnless { it == "-" }.orEmpty(), entry.license,
                tr(R.string.font_size_mib, size)).filter(String::isNotBlank)
        }, marker = { entry -> state.fonts.any { it.id == entry.digest } }) { selected = it.family }
        if (previewFace != null) TerminalPreview(LocalTerminalPalette.current, previewFace)
        state.fontProgress?.let {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(it, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
internal fun OnlineSchemeDialog(controller: WorkspaceController, close: () -> Unit, import: (String, TerminalPalette) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var refresh by rememberSaveable { mutableIntStateOf(0) }
    var selection by rememberSaveable { mutableStateOf<String?>(null) }
    val catalog = remoteCatalog(refresh, controller::onlineTerminalSchemes)
    val chosen = catalog.items.firstOrNull { it.file == selection }
    var palette by remember(chosen, refresh) { mutableStateOf<TerminalPalette?>(null) }
    var error by remember(chosen, refresh) { mutableStateOf<String?>(null) }
    LaunchedEffect(chosen, refresh) {
        if (chosen == null) return@LaunchedEffect
        try {
            palette = controller.loadTerminalScheme(chosen)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.localizedMessage ?: tr(R.string.appearance_catalog_invalid)
        }
    }
    AppearanceDialog(tr(R.string.appearance_online_schemes), close, actions = {
        Text("iTerm2-Color-Schemes", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Button(onClick = { palette?.let { import(checkNotNull(chosen).name, it) } }, enabled = palette != null) {
            Text(tr(R.string.appearance_import_scheme))
        }
    }) {
        SearchCatalog(query, { query = it }, catalog.loading) { refresh++ }
        val search = query.trim()
        val rows = remember(catalog.items, search) { catalog.items.filter { it.name.contains(search, ignoreCase = true) } }
        CatalogList(catalog, rows, OnlinePalette::file, selection, OnlinePalette::name) { selection = it.file }
        val display = palette
        if (display != null) TerminalPreview(display, LocalTerminalTypeface.current)
        else if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        else if (chosen != null) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun SearchCatalog(value: String, edit: (String) -> Unit, loading: Boolean, refresh: () -> Unit) {
    val focus = LocalFocusManager.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        TextField(
            value = value,
            onValueChange = edit,
            modifier = Modifier.weight(1f),
            singleLine = true,
            shape = SearchBarDefaults.inputFieldShape,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
            placeholder = { Text(tr(R.string.appearance_search)) },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = if (value.isNotEmpty()) ({
                IconButton(onClick = { edit("") }) { Icon(Icons.Default.Close, tr(R.string.appearance_clear_search)) }
            }) else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        )
        IconButton(onClick = refresh, enabled = !loading) { Icon(Icons.Default.Refresh, tr(R.string.appearance_reload)) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <T> ColumnScope.CatalogList(catalog: CatalogResult<T>, entries: List<T>, id: (T) -> String, selected: String?,
    title: (T) -> String, metadata: (T) -> List<String> = { emptyList() }, marker: (T) -> Boolean = { false }, choose: (T) -> Unit) {
    if (entries.isEmpty()) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (catalog.loading) CircularProgressIndicator(Modifier.size(30.dp))
            else Text(catalog.error ?: tr(R.string.appearance_no_matches),
                color = if (catalog.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    if (catalog.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    catalog.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    val motion = MaterialTheme.motionScheme
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        itemsIndexed(entries, key = { _, item -> id(item) }) { index, item ->
            val active = selected == id(item)
            val top = if (index == 0) 18.dp else 6.dp
            val bottom = if (index == entries.lastIndex) 18.dp else 6.dp
            val installed = marker(item)
            val surface by animateColorAsState(
                if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                motion.fastEffectsSpec(), label = "Catalog selection")
            val mark by animateFloatAsState(if (active || installed) 1f else 0f, motion.fastEffectsSpec(), label = "Catalog mark")
            Surface(onClick = { choose(item) }, modifier = Modifier.fillMaxWidth().semantics { this.selected = active },
                shape = RoundedCornerShape(top, top, bottom, bottom),
                color = surface) {
                Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(title(item), style = MaterialTheme.typography.titleSmall)
                        val badges = metadata(item)
                        if (badges.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            badges.forEach { MetadataBadge(it) }
                        }
                    }
                    Icon(Icons.Default.Check,
                        if (installed) tr(R.string.appearance_font_installed) else null, Modifier.size(19.dp).alpha(mark))
                }
            }
        }
    }
}
