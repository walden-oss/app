package com.w57736e.walden.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.terminal.TerminalHistory
import com.w57736e.walden.tr

private enum class DebugSection { Probe, Logs }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Debug(state: WorkspaceState, controller: WorkspaceController, onGraphics: (Int?) -> Unit,
    onGuestPreset: (Int) -> Unit) {
    var section by rememberSaveable { mutableStateOf(DebugSection.Probe) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PrimaryTabRow(selectedTabIndex = section.ordinal) {
            for (tab in DebugSection.entries) {
                Tab(selected = section == tab, onClick = { section = tab }, text = {
                    Text(tr(if (tab == DebugSection.Probe) R.string.probe_settings else R.string.text_session_log))
                })
            }
        }
        val motion = MaterialTheme.motionScheme
        val end = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
        val states = rememberSaveableStateHolder()
        AnimatedContent(section, Modifier.fillMaxWidth().clipToBounds(), transitionSpec = {
            workspacePageMotion(motion, if (targetState.ordinal > initialState.ordinal) end else -end, travel = .10f)
        }, label = "Debug tab") { active ->
            states.SaveableStateProvider(active.name) {
                when (active) {
                    DebugSection.Probe -> DebugProbeSettings(state, controller, onGraphics, onGuestPreset)
                    DebugSection.Logs -> SessionLogs(state, controller)
                }
            }
        }
    }
}

@Composable
private fun SessionLogs(state: WorkspaceState, controller: WorkspaceController) {
    var exportText by remember { mutableStateOf("") }
    val exportLog = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) controller.exportLog(uri, exportText)
        exportText = ""
    }
    var selectableLog by remember { mutableStateOf(false) }
    var archive by rememberSaveable { mutableStateOf<Long?>(null) }
    val date = remember { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM) }
    val entries = state.logHistory
    val chosen = entries.firstOrNull { it.time == archive } ?: if (state.running) null else entries.firstOrNull()
    val text = chosen?.text ?: controller.liveLog.collectAsState().value
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (text.isBlank() && entries.isEmpty()) Text(tr(R.string.no_session_logs))
        else SettingsPanel(tr(R.string.text_session_log)) {
            val live = Long.MIN_VALUE
            val choices = (if (state.running) listOf(live) else emptyList()) + entries.map { it.time }
            if (choices.isNotEmpty()) CatalogSelect(tr(R.string.text_session_log), chosen?.time ?: live, choices, { time ->
                if (time == live) tr(R.string.current_session_log) else {
                    val entry = entries.first { it.time == time }
                    val timestamp = date.format(java.util.Date(time))
                    if (entry.distribution.isEmpty()) timestamp else tr(R.string.session_log_entry, entry.distribution, timestamp)
                }
            }) { time -> archive = time.takeUnless { it == live } }
            if (text.isNotBlank()) TerminalHistory(text)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { selectableLog = true }, enabled = text.isNotBlank()) {
                    Text(tr(R.string.select_log_text))
                }
                TextButton(onClick = {
                    exportText = text
                    exportLog.launch("workspace-session.log")
                }, enabled = text.isNotBlank()) { Text(tr(R.string.text_export_log)) }
            }
            if (selectableLog) {
                val plain = remember(text) { text.replace(logEscape, "").replace("\r\n", "\n") }
                AlertDialog(onDismissRequest = { selectableLog = false },
                    title = { Text(tr(R.string.text_session_log)) },
                    text = {
                        SelectionContainer {
                            Text(plain, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace))
                        }
                    },
                    confirmButton = { TextButton(onClick = { selectableLog = false }) { Text(tr(R.string.workspace_close)) } })
            }
        }
    }
}

private val logEscape = Regex("\u001b(?:\\[[0-?]*[ -/]*[@-~]|\\][^\u0007\u001b]*(?:\u0007|\u001b\\\\)|[@-_])")
