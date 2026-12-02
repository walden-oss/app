package com.w57736e.walden.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.runtime.ReadinessCheck
import com.w57736e.walden.runtime.ReadinessReport
import com.w57736e.walden.tr

internal fun readinessStatus(report: ReadinessReport?) = when {
    report == null || report.checking -> R.string.workspace_checking
    report.blocked -> R.string.workspace_check_attention
    report.ready -> R.string.text_ready
    else -> R.string.workspace_check_partial
}

@Composable
internal fun ReadinessGlyph(report: ReadinessReport?, modifier: Modifier = Modifier) {
    when {
        report == null || report.checking -> CircularProgressIndicator(modifier, strokeWidth = 2.dp)
        report.ready -> Icon(Icons.Default.Check, null, modifier)
        else -> Icon(Icons.Default.Warning, null, modifier)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ReadinessDialog(
    state: WorkspaceState, refresh: () -> Unit, connectShizuku: () -> Unit, close: () -> Unit,
) {
    val container = state.selected ?: return
    val report = state.readiness?.takeIf { it.distributionId == container.id }
    val lastLaunch = state.lastLaunch?.takeIf { it.distributionId == container.id }?.checks.orEmpty()
    val lastDesktop = state.desktopResult?.takeIf { it.first == container.id }?.second
    var opened by rememberSaveable(container.id) { mutableStateOf<String?>(null) }
    val checks = buildList {
        addAll(report?.checks.orEmpty())
        report?.detail?.let { add(ReadinessCheck("probe", tr(R.string.workspace_check_probe), false, it, required = true)) }
        add(ReadinessCheck("shizuku", "Shizuku", state.shizukuAuthorized, state.shizuku,
            badge = if (!state.shizukuAuthorized && report?.failed("host-cpu") != true)
                tr(R.string.workspace_check_optional) else null))
        if (lastLaunch.isNotEmpty()) add(ReadinessCheck("last-session", tr(R.string.workspace_check_last_session),
            if (lastLaunch.any { it.passed == false }) false else lastLaunch.firstOrNull { it.key == "result" }?.passed,
            tr(R.string.workspace_check_last_session_detail)))
        if (lastDesktop != null) add(ReadinessCheck("last-desktop", tr(R.string.workspace_check_last_launch),
            lastDesktop, tr(if (lastDesktop) R.string.workspace_frame_ready else R.string.workspace_frame_missing)))
    }.sortedBy {
        when {
            it.key == "launcher" -> 0
            it.passed == false -> 1
            else -> 2
        }
    }
    val detail = checks.firstOrNull { it.key == opened }
    val overviewScroll = rememberScrollState()
    val motion = MaterialTheme.motionScheme
    val end = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val status = if (state.running && (report == null || report.checking)) R.string.workspace_check_session_active
        else readinessStatus(report)
    val colors = MaterialTheme.colorScheme

    AlertDialog(
        onDismissRequest = { if (detail == null) close() else opened = null },
        title = if (detail?.key == "shizuku") null else { { Text(detail?.label ?: tr(R.string.workspace_check_details)) } },
        text = {
            AnimatedContent(detail?.key, Modifier.fillMaxWidth().clipToBounds(), transitionSpec = {
                // Let the dialog measure the incoming page at its full height while the pages slide.
                workspacePageMotion(motion, if (targetState == null) -end else end, travel = .12f) using null
            }, label = "Readiness details") { detailKey ->
                val entry = checks.firstOrNull { it.key == detailKey }
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(if (entry == null) overviewScroll else rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (entry?.key) {
                        null -> {
                            val warning = report != null && !report.checking && !report.ready
                            Surface(
                                color = if (warning) colors.errorContainer else colors.primaryContainer,
                                contentColor = if (warning) colors.onErrorContainer else colors.onPrimaryContainer,
                                shape = MaterialTheme.shapes.large,
                            ) {
                                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    if (status == R.string.workspace_check_session_active) Icon(Icons.Default.Check, null, Modifier.size(24.dp))
                                    else ReadinessGlyph(report, Modifier.size(24.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(tr(status), style = MaterialTheme.typography.titleMedium)
                                        Text(container.name, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                                checks.forEachIndexed { index, check ->
                                    ReadinessRow(check, first = index == 0, last = index == checks.lastIndex) { opened = check.key }
                                }
                            }
                        }
                        "shizuku" -> {
                            ShizukuBanner(state.shizuku, state.shizukuAuthorized, connectShizuku)
                            Text(tr(R.string.workspace_check_shizuku_detail), style = MaterialTheme.typography.bodyMedium)
                        }
                        "last-session" -> for (entry in lastLaunch) ReadinessDetail(entry, showTitle = true)
                        else -> ReadinessDetail(entry, showTitle = false)
                    }
                }
            }
        },
        confirmButton = {
            if (detail != null) TextButton(onClick = { opened = null }) { Text(tr(R.string.text_back)) }
            else if (!state.running) {
                Button(onClick = refresh, enabled = report?.checking != true) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    Text(tr(R.string.workspace_check_again), Modifier.padding(start = 8.dp))
                }
            } else TextButton(onClick = close) { Text(tr(R.string.workspace_close)) }
        },
        dismissButton = {
            if (detail == null && !state.running) TextButton(onClick = close) { Text(tr(R.string.workspace_close)) }
        },
    )
}

@Composable
private fun ReadinessRow(check: ReadinessCheck, first: Boolean, last: Boolean, open: () -> Unit) {
    val top = if (first) 16.dp else 4.dp
    val bottom = if (last) 16.dp else 4.dp
    val colors = MaterialTheme.colorScheme
    Surface(onClick = open, shape = RoundedCornerShape(top, top, bottom, bottom),
        color = colors.surfaceContainerHighest) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (check.passed) {
                true -> Icon(Icons.Default.Check, tr(R.string.text_ready), Modifier.size(18.dp), tint = colors.primary)
                false -> Icon(Icons.Default.Warning, tr(R.string.workspace_check_failed), Modifier.size(18.dp),
                    tint = if (check.required) colors.error else colors.tertiary)
                null -> Spacer(Modifier.size(18.dp))
            }
            Text(check.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            check.badge?.let { ReadinessBadge(it) }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReadinessDetail(check: ReadinessCheck, showTitle: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (showTitle) Text(check.label, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            check.passed?.let { ReadinessBadge(tr(if (it) R.string.text_ready else R.string.workspace_check_failed), alert = !it) }
            check.badge?.let { ReadinessBadge(it) }
        }
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(check.detail, style = MaterialTheme.typography.bodyMedium)
                check.evidence?.takeIf(String::isNotBlank)?.let { evidence ->
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                        Text(evidence, Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadinessBadge(text: String, alert: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (alert) colors.errorContainer else colors.secondaryContainer,
        contentColor = if (alert) colors.onErrorContainer else colors.onSecondaryContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(text, Modifier.padding(horizontal = 7.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
    }
}
