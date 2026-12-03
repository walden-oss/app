package com.w57736e.walden.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.tr
import kotlinx.coroutines.flow.StateFlow

private val terminalEscapes = Regex("""\u001B\[[0-?]*[ -/]*[@-~]|\u001B][^\u0007\u001B]*(?:\u0007|\u001B\\)|[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]""")

private fun startupLines(text: String, count: Int): List<String> {
    val recent = ArrayDeque<String>(count)
    var end = text.length
    val limit = (end - 8192).coerceAtLeast(0)
    while (end > limit && recent.size < count) {
        val newline = text.lastIndexOf('\n', end - 1).coerceAtLeast(limit - 1)
        val line = terminalEscapes.replace(text.substring(newline + 1, end), "").trimEnd()
        if (line.isNotBlank()) recent.addFirst(line)
        end = newline
    }
    return recent
}

@Composable
internal fun BoxScope.DesktopStartupStatus(log: StateFlow<String>?, loading: Boolean, overlay: Boolean, timedOut: Boolean = false) {
    if (!loading) return
    val text = log?.collectAsState()?.value.orEmpty()
    val lines = remember(text, overlay) { startupLines(text, if (overlay) 8 else 1) }
    Surface(Modifier.align(Alignment.Center).padding(12.dp).widthIn(max = 440.dp),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WorkspaceLoadingIndicator(Modifier.size(32.dp))
            Text(lines.lastOrNull() ?: tr(if (timedOut) R.string.workspace_frame_missing else R.string.workspace_frame_wait),
                style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    if (overlay && lines.isNotEmpty()) {
        val style = MaterialTheme.typography.labelSmall
        Text(remember(lines) { lines.joinToString("\n") }, Modifier.align(androidx.compose.ui.AbsoluteAlignment.TopLeft).padding(4.dp),
            color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Left, softWrap = false, maxLines = 8,
            style = style.copy(lineHeight = style.fontSize, platformStyle = PlatformTextStyle(includeFontPadding = false)))
    }
}
