package com.w57736e.walden.ui

import android.content.Context
import android.content.pm.ShortcutManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.launcher.LauncherCatalog
import com.w57736e.walden.launcher.LauncherApp
import com.w57736e.walden.launcher.WindowRequest
import com.w57736e.walden.launcher.pinApp
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.preset.GuestAction
import com.w57736e.walden.tr
import kotlinx.coroutines.CancellationException
import java.util.Locale

@Composable
internal fun AppLauncherDialog(distribution: Distribution, action: GuestAction, controller: WorkspaceController,
                              dismiss: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("app-launcher", Context.MODE_PRIVATE) }
    var grid by remember { mutableStateOf(preferences.getBoolean("grid", false)) }
    var query by rememberSaveable { mutableStateOf("") }
    var index by rememberSaveable { mutableIntStateOf(0) }
    var catalog by remember(distribution.id) { mutableStateOf<LauncherCatalog?>(null) }
    val apps = catalog?.apps
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(distribution.id, distribution.storageId) {
        try { catalog = controller.desktopApps(distribution) }
        catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) { failure = error.localizedMessage ?: tr(R.string.launcher_scan_failed) }
    }
    val whitespace = remember { Regex("\\s+") }
    val results = remember(apps, query) {
        val words = query.lowercase(Locale.ROOT).split(whitespace).filter(String::isNotEmpty)
        if (words.isEmpty()) apps.orEmpty() else apps.orEmpty().mapNotNull { app ->
            app.entry.score(words)?.let { it to app }
        }.sortedBy { it.first }.map { it.second }
    }
    fun launch(app: LauncherApp, withMangoHud: Boolean = false) {
        if (app.entry.terminal) {
            val command = catalog?.command(app, withMangoHud) ?: return
            if (!controller.start(action = action, launcherCommand = command)) {
                controller.message(tr(R.string.launcher_container_busy))
                return
            }
        } else context.startActivity(WindowRequest.create(distribution.id, action.id, app.entry.id, withMangoHud).intent(context))
        dismiss()
    }
    val canPin = remember(context) { context.getSystemService(ShortcutManager::class.java).isRequestPinShortcutSupported }
    val focus = remember { FocusRequester() }
    val scroll = rememberLazyGridState()
    LaunchedEffect(index, query, grid) {
        if (index in results.indices && (index == 0 || scroll.layoutInfo.visibleItemsInfo.none { it.index == index }))
            scroll.scrollToItem(index)
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.padding(16.dp).widthIn(max = 620.dp).fillMaxWidth()) {
            val columns = if (grid) ((maxWidth - 32.dp).value / 104).toInt().coerceAtLeast(1) else 1
            val rows = ((apps?.size ?: 3).coerceAtLeast(1) + columns - 1) / columns
            val rowHeight = if (grid) 100.dp else 58.dp
            val height = minOf(100.dp + rowHeight * rows, maxHeight * .88f, 600.dp)
            Surface(Modifier.fillMaxWidth().height(height).semantics { paneTitle = action.label },
                shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SettingsField(query, { query = it; index = 0 }, Modifier.weight(1f).focusRequester(focus)
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (event.key) {
                                    Key.DirectionDown -> index = (index + 1).coerceAtMost(results.lastIndex.coerceAtLeast(0))
                                    Key.DirectionUp -> index = (index - 1).coerceAtLeast(0)
                                    Key.Enter, Key.NumPadEnter -> results.getOrNull(index)?.let { launch(it) }
                                    Key.Escape -> dismiss()
                                    else -> return@onPreviewKeyEvent false
                                }
                                true
                            }, label = { Text(tr(R.string.launcher_search), maxLines = 1) },
                            leadingIcon = { Icon(Icons.Default.Search, null) },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false),
                            keyboardActions = KeyboardActions(onGo = { results.getOrNull(index)?.let { launch(it) } }))
                        ChoiceGroup(listOf(false, true), grid, {
                            grid = it
                            preferences.edit().putBoolean("grid", it).apply()
                        }, Modifier.width(100.dp), accessibleLabel = {
                            tr(if (it) R.string.launcher_grid else R.string.launcher_list)
                        }, contentPadding = PaddingValues(0.dp)) {
                            Icon(painterResource(if (it) R.drawable.ic_app_grid else R.drawable.ic_app_list), null)
                        }
                    }
                    if (results.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (apps == null && failure == null) WorkspaceLoadingIndicator()
                        else Text(failure ?: tr(if (query.isBlank()) R.string.launcher_empty else R.string.launcher_no_match),
                            style = MaterialTheme.typography.bodyMedium)
                    } else LazyVerticalGrid(GridCells.Fixed(columns), state = scroll,
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        itemsIndexed(results, key = { _, app -> app.entry.id }) { i, app ->
                            AppItem(app, grid, i == index, { launch(app) },
                                if (canPin && !app.entry.terminal) ({
                                    pinApp(context, distribution.id, action.id, app)
                                }) else null, if (catalog?.mangoHud != null) ({ launch(app, true) }) else null)
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

@Composable
private fun AppItem(app: LauncherApp, grid: Boolean, selected: Boolean, launch: () -> Unit, pin: (() -> Unit)?, mango: (() -> Unit)?) {
    var menu by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    Box {
        Surface(modifier = Modifier.fillMaxWidth().clip(shape).combinedClickable(onClick = launch,
            onLongClick = if (pin != null || mango != null) ({ menu = true }) else null),
            shape = shape, color = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh) {
            val icon: @Composable () -> Unit = {
                val size = Modifier.size(if (grid) 44.dp else 34.dp)
                if (app.icon != null) Image(app.icon.asImageBitmap(), null, size)
                else Icon(painterResource(R.drawable.ic_app_grid), null, size.padding(5.dp), tint = colors.primary)
            }
            if (grid) Column(Modifier.fillMaxWidth().heightIn(min = 96.dp).padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                icon()
                Text(app.entry.name, style = MaterialTheme.typography.labelLarge, maxLines = 2, textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis)
            } else Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                icon()
                Text(app.entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (mango != null) DropdownMenuItem(text = { Text(tr(R.string.launcher_mangohud)) }, onClick = { menu = false; mango() })
            if (pin != null) DropdownMenuItem(text = { Text(tr(R.string.launcher_pin)) }, onClick = { menu = false; pin() })
        }
    }
}
