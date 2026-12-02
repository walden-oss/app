package com.w57736e.walden.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.tr
import kotlin.math.roundToInt

private enum class Reveal { Closed, Open }

@Composable
internal fun ContainerRows(state: WorkspaceState, controller: WorkspaceController, configure: (Distribution) -> Unit) {
    var openId by remember { mutableStateOf<String?>(null) }
    var confirmId by rememberSaveable { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        state.distributions.forEachIndexed { index, distribution ->
            key(distribution.id) {
                val top = if (index == 0) 20.dp else 5.dp
                val bottom = if (index == state.distributions.lastIndex) 20.dp else 5.dp
                ContainerRow(
                    distribution, active = state.selected?.id == distribution.id, openId, top, bottom,
                    runtime = distribution.runtime(state.defaults.runtime).label,
                    editable = !state.running && !state.importing, removable = canRemove(state, distribution),
                    onRevealed = { revealed ->
                        if (revealed) openId = distribution.id else if (openId == distribution.id) openId = null
                    },
                    select = { controller.select(distribution) },
                    configure = { configure(distribution) },
                    remove = { confirmId = distribution.id },
                )
            }
        }
    }
    state.distributions.firstOrNull { it.id == confirmId }?.let { distribution ->
        DeleteContainerDialog(distribution, canRemove(state, distribution), close = { confirmId = null }) {
            controller.deleteContainer(distribution)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContainerRow(distribution: Distribution, active: Boolean, openId: String?, top: Dp, bottom: Dp,
    runtime: String, editable: Boolean, removable: Boolean, onRevealed: (Boolean) -> Unit,
    select: () -> Unit, configure: () -> Unit, remove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val buttonWidth = 60.dp
    val gap = 2.dp
    val revealWidth = buttonWidth * 2 + gap * 2
    val travel = with(LocalDensity.current) { revealWidth.toPx() }
    val anchors = remember(travel) {
        DraggableAnchors {
            Reveal.Closed at 0f
            Reveal.Open at -travel
        }
    }
    val drag = remember { AnchoredDraggableState(Reveal.Closed, anchors) }
    val scope = rememberCoroutineScope()
    val revealed = drag.settledValue == Reveal.Open
    val settings = tr(R.string.container_settings)
    val delete = tr(deleteLabel(distribution))
    LaunchedEffect(anchors) { drag.updateAnchors(anchors) }
    LaunchedEffect(revealed) { onRevealed(revealed) }
    LaunchedEffect(openId, editable) {
        if ((!editable || (openId != null && openId != distribution.id)) && drag.currentValue != Reveal.Closed)
            drag.animateTo(Reveal.Closed)
    }
    val fraction = (-drag.requireOffset() / travel).coerceIn(0f, 1f)
    val innerCorner = 5.dp
    val mainShape = RoundedCornerShape(topStart = top, topEnd = top + (innerCorner - top) * fraction,
        bottomStart = bottom, bottomEnd = bottom + (innerCorner - bottom) * fraction)
    val trailingShape = RoundedCornerShape(topStart = innerCorner, topEnd = innerCorner + (top - innerCorner) * fraction,
        bottomStart = innerCorner, bottomEnd = innerCorner + (bottom - innerCorner) * fraction)
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
            .anchoredDraggable(drag, Orientation.Horizontal, enabled = editable),
    ) {
        Row(Modifier.matchParentSize().offset { IntOffset((travel + drag.requireOffset()).roundToInt(), 0) },
            horizontalArrangement = Arrangement.spacedBy(gap, Alignment.End)) {
            Surface(onClick = configure, modifier = Modifier.width(buttonWidth).fillMaxHeight(),
                enabled = editable && revealed, color = colors.secondaryContainer,
                shape = RoundedCornerShape(innerCorner)) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Settings, settings) }
            }
            Surface(onClick = remove, modifier = Modifier.width(buttonWidth).fillMaxHeight(),
                enabled = removable && revealed, color = colors.errorContainer,
                shape = trailingShape) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Delete, delete, tint = colors.onErrorContainer) }
            }
        }
        Surface(onClick = {
            if (revealed) scope.launch { drag.animateTo(Reveal.Closed) } else select()
        }, modifier = Modifier.fillMaxWidth().offset { IntOffset(drag.requireOffset().roundToInt(), 0) }.semantics {
            selected = active
            customActions = buildList {
                if (editable) add(CustomAccessibilityAction(settings) { configure(); true })
                if (removable) add(CustomAccessibilityAction(delete) { remove(); true })
            }
        }, color = if (active) colors.primaryContainer else colors.surfaceContainerHigh, shape = mainShape) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingGlyph(SettingSection.Linux, Modifier.size(22.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(distribution.name, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        distribution.release?.let { release ->
                            if (!distribution.name.contains(release.id, ignoreCase = true)) ContainerBadge(release.id)
                            if (release.displayVersion.isNotEmpty()) ContainerBadge(release.displayVersion)
                        }
                        distribution.architecture?.let { ContainerBadge(it.nameOnLinux) }
                        ContainerBadge(runtime)
                        distribution.external?.let { ContainerBadge(it.user) }
                    }
                    distribution.external?.let {
                        Text(it.path, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun ContainerBadge(text: String) {
    Surface(shape = RoundedCornerShape(5.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Text(text, Modifier.padding(horizontal = 7.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun ContainerDeleteButton(distribution: Distribution, state: WorkspaceState, controller: WorkspaceController) {
    var confirm by rememberSaveable(distribution.id) { mutableStateOf(false) }
    val enabled = canRemove(state, distribution)
    TextButton(
        onClick = { confirm = true },
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
    ) {
        Icon(Icons.Default.Delete, null, Modifier.size(18.dp))
        Text(tr(deleteLabel(distribution)), Modifier.padding(start = 6.dp))
    }
    if (confirm) DeleteContainerDialog(distribution, enabled, close = { confirm = false }) {
        controller.deleteContainer(distribution)
    }
}

@Composable
private fun DeleteContainerDialog(distribution: Distribution, enabled: Boolean, close: () -> Unit, remove: () -> Unit) {
    val label = tr(deleteLabel(distribution))
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Default.Delete, null, tint = colors.error) },
        title = { Text(label) },
        text = {
            val message = if (distribution.external == null) tr(R.string.container_delete_prompt, distribution.name)
                else tr(R.string.container_unlink_prompt, distribution.name, distribution.external.path)
            Text(message)
        },
        confirmButton = {
            Button(onClick = {
                close()
                remove()
            }, enabled = enabled,
                colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)) { Text(label) }
        },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.text_cancel)) } },
    )
}

private fun canRemove(state: WorkspaceState, distribution: Distribution) =
    !state.importing && !state.running && state.rootfs.install?.targetId != distribution.id

private fun deleteLabel(distribution: Distribution) =
    if (distribution.external == null) R.string.container_delete else R.string.container_unlink
