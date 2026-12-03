package com.w57736e.walden.ui

import android.content.Context
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.roundToInt
import android.content.pm.ShortcutManager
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppLauncherDialog(distribution: Distribution, action: GuestAction, controller: WorkspaceController,
                              dismiss: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("app-launcher", Context.MODE_PRIVATE) }
    var layout by remember { mutableStateOf(LauncherLayout.entries.find { it.name == preferences.getString("layout", null) }
        ?: if (preferences.getBoolean("grid", false)) LauncherLayout.Grid else LauncherLayout.List) }
    var gridColumns by remember { mutableIntStateOf(preferences.getInt("grid-columns", 0)) }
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
    val scheme = MaterialTheme.colorScheme
    val itemColors = ListItemDefaults.segmentedColors(containerColor = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface, selectedContainerColor = scheme.surfaceContainerHigh,
        selectedContentColor = scheme.onSurface)
    val focus = remember { FocusRequester() }
    val scroll = rememberLazyGridState()
    LaunchedEffect(index, query, layout) {
        if (index in results.indices && (index == 0 || scroll.layoutInfo.visibleItemsInfo.none { it.index == index }))
            scroll.scrollToItem(index)
    }
    val close by rememberUpdatedState(dismiss)
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
            Spacer(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { close() } })
            val dialogWidth = (maxWidth - 32.dp).coerceIn(1.dp, 620.dp)
            val stacked = dialogWidth < 440.dp
            val columns = when (layout) {
                LauncherLayout.List -> 1
                LauncherLayout.Columns -> 2
                LauncherLayout.Grid -> gridColumns.takeIf { it in 3..7 } ?: ((dialogWidth - 32.dp) / 96.dp).toInt().coerceIn(3, 7)
            }
            val rows = ((apps?.size ?: columns * 2).coerceAtLeast(1) + columns - 1) / columns
            val gap = if (layout == LauncherLayout.List) ListItemDefaults.SegmentedGap else 6.dp
            val itemHeight = if (layout == LauncherLayout.Grid) gridTileHeight else launcherRowHeight
            val target = minOf((if (stacked) 156.dp else 100.dp) + itemHeight * rows + gap * (rows - 1), (maxHeight - 32.dp).coerceAtLeast(1.dp) * .9f, 600.dp)
            val height by animateDpAsState(target, tween(200, easing = FastOutSlowInEasing), label = "Launcher height")
            val latestColumns by rememberUpdatedState(columns)
            val zoomable = layout == LauncherLayout.Grid
            val gestures = Modifier.pointerInput(preferences, zoomable) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val start = latestColumns
                    var count = start
                    var zoomFactor = 1f
                    var pinching = false
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } >= 2) {
                            pinching = true
                            if (zoomable) {
                                zoomFactor = (zoomFactor * event.calculateZoom()).coerceIn(start / 7f, start / 3f)
                                val next = (start / zoomFactor).roundToInt().coerceIn(3, 7)
                                if (next != count) { count = next; gridColumns = next }
                            }
                        }
                        if (pinching) event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    if (pinching && count != start) preferences.edit().putInt("grid-columns", count).apply()
                }
            }
            Surface(Modifier.width(dialogWidth).height(height).semantics { paneTitle = action.label },
                shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val search: @Composable (Modifier) -> Unit = { modifier ->
                        SettingsField(query, { query = it; index = 0 }, modifier.focusRequester(focus)
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                val step = when (event.key) {
                                    Key.DirectionDown -> columns
                                    Key.DirectionUp -> -columns
                                    Key.DirectionLeft -> if (columns > 1 && query.isEmpty()) -1 else return@onPreviewKeyEvent false
                                    Key.DirectionRight -> if (columns > 1 && query.isEmpty()) 1 else return@onPreviewKeyEvent false
                                    Key.Enter, Key.NumPadEnter -> { results.getOrNull(index)?.let { launch(it) }; return@onPreviewKeyEvent true }
                                    Key.Escape -> { dismiss(); return@onPreviewKeyEvent true }
                                    else -> return@onPreviewKeyEvent false
                                }
                                index = (index + step).coerceIn(0, results.lastIndex.coerceAtLeast(0))
                                true
                            }, label = { Text(tr(R.string.launcher_search), maxLines = 1) }, leadingIcon = { Icon(Icons.Default.Search, null) },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false),
                            keyboardActions = KeyboardActions(onGo = { results.getOrNull(index)?.let { launch(it) } }))
                    }
                    val choose: (LauncherLayout) -> Unit = {
                        layout = it
                        preferences.edit().putString("layout", it.name).apply()
                    }
                    if (stacked) {
                        search(Modifier.fillMaxWidth())
                        LayoutChoices(layout, choose, Modifier.fillMaxWidth())
                    } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        search(Modifier.weight(1f))
                        LayoutChoices(layout, choose, Modifier.width(224.dp))
                    }
                    if (results.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (apps == null && failure == null) WorkspaceLoadingIndicator()
                        else Text(failure ?: tr(if (query.isBlank()) R.string.launcher_empty else R.string.launcher_no_match),
                            style = MaterialTheme.typography.bodyMedium)
                    } else LazyVerticalGrid(GridCells.Fixed(columns), modifier = gestures, state = scroll,
                        horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
                        itemsIndexed(results, key = { _, app -> app.entry.id }) { i, app ->
                            LauncherItem(app, layout, i, results.size, i == index, itemColors, { launch(app) },
                                if (canPin && !app.entry.terminal) ({ pinApp(context, distribution.id, action.id, app) }) else null,
                                if (catalog?.mangoHud != null) ({ launch(app, true) }) else null)
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
