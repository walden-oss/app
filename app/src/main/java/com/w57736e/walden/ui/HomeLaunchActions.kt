package com.w57736e.walden.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.preset.GuestAction
import com.w57736e.walden.preset.GuestActionKind
import com.w57736e.walden.preset.GuestLaunch
import com.w57736e.walden.tr

@Composable
internal fun HomeLaunchActions(config: GuestLaunch, hasUser: Boolean, enabled: (GuestAction?) -> Boolean = { true },
                              launch: ((GuestAction?, Boolean) -> Unit)? = null) {
    val actions = config.orderedActions
    val launcher = actions.firstOrNull { it.kind == GuestActionKind.Launcher }
    val userShell = hasUser && config.showUserShell
    val shell = userShell || config.showAdminShell
    val adminLabel = tr(R.string.workspace_admin_terminal)
    @Composable fun terminals(app: GuestAction?) {
        var menu by remember { mutableStateOf(false) }
        Row(Modifier.clip(CircleShape), horizontalArrangement = Arrangement.spacedBy(launcherButtonSpacing),
            verticalAlignment = Alignment.CenterVertically) {
            if (shell) Box {
                ActionSegment(if (userShell) tr(R.string.text_open_terminal) else adminLabel, app == null,
                    first = true, last = app == null, primary = false, enabled = enabled(null),
                    click = launch?.let { { it(null, !userShell) } },
                    hold = if (launch != null && userShell && config.showAdminShell) ({ menu = true }) else null,
                    holdLabel = adminLabel) { SettingGlyph(SettingSection.Linux, Modifier.size(20.dp)) }
                if (menu) DropdownMenu(expanded = true, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(adminLabel) }, onClick = { menu = false; launch?.invoke(null, true) })
                }
            }
            if (app != null) ActionSegment(app.label, true, !shell, true, app.id == config.primaryId,
                enabled(app), launch?.let { { it(app, false) } }) {
                Icon(painterResource(R.drawable.ic_app_grid), null, Modifier.size(20.dp))
            }
        }
    }
    for (action in actions) {
        if (action == launcher) terminals(action)
        else if (action.kind == GuestActionKind.Launcher) ActionSegment(action.label, true, true, true,
            action.id == config.primaryId, enabled(action), launch?.let { { it(action, false) } }) {
            Icon(painterResource(R.drawable.ic_app_grid), null, Modifier.size(20.dp))
        } else ActionSegment(action.label, true, true, true, action.id == config.primaryId,
            enabled(action), launch?.let { { it(action, false) } })
    }
    if (launcher == null && shell) terminals(null)
}

@Composable
private fun ActionSegment(label: String, showLabel: Boolean, first: Boolean, last: Boolean, primary: Boolean,
                          enabled: Boolean, click: (() -> Unit)?, hold: (() -> Unit)? = null, holdLabel: String? = null,
                          icon: (@Composable () -> Unit)? = null) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val inside by animateDpAsState(if (pressed) 14.dp else 4.dp, MaterialTheme.motionScheme.fastSpatialSpec())
    val outside by animateDpAsState(if (pressed) 14.dp else 28.dp, MaterialTheme.motionScheme.fastSpatialSpec())
    val start = if (first) outside else inside
    val end = if (last) outside else inside
    val shape = RoundedCornerShape(start, end, end, start)
    val colors = MaterialTheme.colorScheme
    val description = if (showLabel) Modifier else Modifier.semantics { contentDescription = label }
    val action = if (click == null) Modifier else Modifier.combinedClickable(interactionSource = interaction,
        indication = ripple(), enabled = enabled, role = Role.Button, onLongClick = hold,
        onLongClickLabel = holdLabel, onClick = click)
    Surface(Modifier.clip(shape).then(action).then(description), shape = shape,
        color = when { !enabled -> colors.onSurface.copy(alpha = .12f); primary -> colors.primary; else -> colors.secondaryContainer },
        contentColor = when { !enabled -> colors.onSurface.copy(alpha = .38f); primary -> colors.onPrimary; else -> colors.onSecondaryContainer }) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = if (showLabel) 16.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            icon?.invoke()
            if (showLabel) Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
