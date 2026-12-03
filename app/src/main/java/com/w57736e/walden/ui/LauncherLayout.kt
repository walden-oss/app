package com.w57736e.walden.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.launcher.LauncherApp
import com.w57736e.walden.tr

internal enum class LauncherLayout(val title: Int) {
    List(R.string.launcher_list), Columns(R.string.launcher_columns), Grid(R.string.launcher_grid)
}

internal val gridTileHeight = 84.dp
internal val launcherRowHeight = 56.dp

@Composable
internal fun LayoutChoices(layout: LauncherLayout, choose: (LauncherLayout) -> Unit, modifier: Modifier) {
    val motion = MaterialTheme.motionScheme
    ChoiceGroup(LauncherLayout.entries, layout, choose, modifier, widthWeight = { if (it == layout) 2.4f else 1f },
        accessibleLabel = { tr(it.title) }, spacing = launcherButtonSpacing, contentPadding = PaddingValues(horizontal = 2.dp)) { mode ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            val glyph = when (mode) {
                LauncherLayout.List -> R.drawable.ic_app_list
                LauncherLayout.Columns -> R.drawable.ic_app_columns
                LauncherLayout.Grid -> R.drawable.ic_app_grid
            }
            Icon(painterResource(glyph), null, Modifier.size(20.dp))
            AnimatedVisibility(mode == layout, enter = expandHorizontally(motion.fastSpatialSpec(), Alignment.Start) +
                fadeIn(motion.fastEffectsSpec()), exit = shrinkHorizontally(motion.fastSpatialSpec(), Alignment.Start) +
                fadeOut(motion.fastEffectsSpec())) {
                Text(tr(mode.title), Modifier.padding(start = 5.dp).clearAndSetSemantics {}, maxLines = 1, softWrap = false,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun AppIcon(app: LauncherApp, size: Dp) {
    if (app.icon != null) Image(remember(app.icon) { app.icon.asImageBitmap() }, null, Modifier.size(size))
    else Icon(painterResource(R.drawable.ic_guest_app), null, Modifier.size(size).padding(4.dp), tint = MaterialTheme.colorScheme.primary)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LauncherItem(app: LauncherApp, layout: LauncherLayout, index: Int, count: Int, selected: Boolean,
                         colors: ListItemColors, launch: () -> Unit, pin: (() -> Unit)?, mango: (() -> Unit)?) {
    var menu by remember { mutableStateOf(false) }
    val hold: (() -> Unit)? = if (pin == null && mango == null) null else ({ menu = true })
    val outline = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null
    Box {
        if (layout == LauncherLayout.List) {
            val shapes = ListItemDefaults.segmentedShapes(index, count)
            SegmentedListItem(selected = selected, onClick = launch, onLongClick = hold, colors = colors, shapes = shapes,
                modifier = Modifier.fillMaxWidth().then(if (outline == null) Modifier else Modifier.border(outline, shapes.selectedShape)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                leadingContent = { AppIcon(app, 32.dp) },
                content = { Text(app.entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis) })
        } else {
            val compact = layout == LauncherLayout.Grid
            val shape = if (compact) MaterialTheme.shapes.medium else MaterialTheme.shapes.large
            Surface(Modifier.fillMaxWidth().height(if (compact) gridTileHeight else launcherRowHeight).clip(shape)
                .combinedClickable(role = Role.Button, onClick = launch, onLongClick = hold), shape = shape,
                border = outline, color = colors.containerColor, contentColor = colors.contentColor) {
                if (compact) Column(Modifier.fillMaxSize().padding(horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
                    AppIcon(app, 40.dp)
                    Text(app.entry.name, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                } else Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AppIcon(app, 32.dp)
                    Text(app.entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (menu) DropdownMenu(expanded = true, onDismissRequest = { menu = false }) {
            if (mango != null) DropdownMenuItem(text = { Text(tr(R.string.launcher_mangohud)) },
                onClick = { menu = false; mango() })
            if (pin != null) DropdownMenuItem(text = { Text(tr(R.string.launcher_pin)) }, onClick = { menu = false; pin() })
        }
    }
}
