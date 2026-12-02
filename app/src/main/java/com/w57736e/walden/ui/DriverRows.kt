package com.w57736e.walden.ui

import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import com.w57736e.walden.R
import com.w57736e.walden.driver.MesaInstall
import com.w57736e.walden.tr

@Composable
internal fun InstalledDriverRows(
    items: List<MesaInstall>, active: String, removable: Boolean, canSelect: (MesaInstall) -> Boolean,
    fallback: String? = null, fallbackDetail: String = "", select: (MesaInstall?) -> Unit, remove: (MesaInstall) -> Unit,
) {
    var open by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<MesaInstall?>(null) }
    val count = items.size + if (fallback == null) 0 else 1
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (fallback != null) SegmentedListItem(onClick = { select(null) },
            shapes = ListItemDefaults.segmentedShapes(0, count), content = { Text(fallback) },
            supportingContent = fallbackDetail.takeIf(String::isNotEmpty)?.let { { Text(it) } },
            trailingContent = if (active.isEmpty()) { { Icon(Icons.Default.Check, tr(R.string.text_active)) } } else null)
        items.forEachIndexed { index, item -> key(item.id) {
            CachedDriverRow(item, index == 0 && fallback == null, index == items.lastIndex, active == item.id, open,
                removable, canSelect(item), { revealed ->
                    if (revealed) open = item.id else if (open == item.id) open = null
                }, { select(item) }, { pending = item })
        } }
    }
    pending?.let { item ->
        val dismiss = { pending = null }
        AlertDialog(onDismissRequest = dismiss, title = { Text(tr(R.string.driver_remove)) },
            text = { Text(tr(R.string.driver_remove_message, item.label)) },
            confirmButton = {
                Button(onClick = { dismiss(); remove(item) }, enabled = removable,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError)) { Text(tr(R.string.driver_remove)) }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text(tr(R.string.text_cancel)) } })
    }
}

private enum class DriverReveal { Closed, Open }

@Composable
private fun CachedDriverRow(item: MesaInstall, first: Boolean, last: Boolean, active: Boolean, open: String?,
    removable: Boolean, selectable: Boolean, reveal: (Boolean) -> Unit, select: () -> Unit, remove: () -> Unit) {
    val width = 60.dp
    val travel = with(LocalDensity.current) { (width + 2.dp).toPx() }
    val anchors = remember(travel) { DraggableAnchors { DriverReveal.Closed at 0f; DriverReveal.Open at -travel } }
    val drag = remember { AnchoredDraggableState(DriverReveal.Closed, anchors) }
    val revealed = drag.settledValue == DriverReveal.Open
    val scope = rememberCoroutineScope()
    val delete = tr(R.string.driver_remove)
    LaunchedEffect(anchors) { drag.updateAnchors(anchors) }
    LaunchedEffect(revealed) { reveal(revealed) }
    LaunchedEffect(open, removable) {
        if ((!removable || (open != null && open != item.id)) && drag.currentValue != DriverReveal.Closed)
            drag.animateTo(DriverReveal.Closed)
    }
    val inner = 5.dp
    val top = if (first) 18.dp else inner
    val bottom = if (last) 18.dp else inner
    val fraction = (-drag.requireOffset() / travel).coerceIn(0f, 1f)
    val front = RoundedCornerShape(topStart = top, topEnd = top + (inner - top) * fraction,
        bottomStart = bottom, bottomEnd = bottom + (inner - bottom) * fraction)
    val back = RoundedCornerShape(topStart = inner, topEnd = inner + (top - inner) * fraction,
        bottomStart = inner, bottomEnd = inner + (bottom - inner) * fraction)
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom))
        .anchoredDraggable(drag, Orientation.Horizontal, enabled = removable)) {
        Box(Modifier.matchParentSize().offset { IntOffset((travel + drag.requireOffset()).roundToInt(), 0) },
            contentAlignment = Alignment.CenterEnd) {
            Surface(onClick = remove, modifier = Modifier.width(width).fillMaxHeight(),
                enabled = removable && revealed, color = colors.errorContainer, shape = back) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Delete, delete, tint = colors.onErrorContainer) }
            }
        }
        Surface(onClick = {
            if (revealed) scope.launch { drag.animateTo(DriverReveal.Closed) } else select()
        }, modifier = Modifier.fillMaxWidth().offset { IntOffset(drag.requireOffset().roundToInt(), 0) }.semantics {
            selected = active
            if (removable) customActions = listOf(CustomAccessibilityAction(delete) { remove(); true })
        }, enabled = revealed || selectable, shape = front,
            color = if (active) colors.primaryContainer else colors.surfaceContainerHigh) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(item.label, style = MaterialTheme.typography.titleSmall)
                    DriverSummary(item.target, item.architecture, source = item.source?.label, variant = item.match.variant)
                }
                if (active) Icon(Icons.Default.Check, tr(R.string.text_active))
            }
        }
    }
}
