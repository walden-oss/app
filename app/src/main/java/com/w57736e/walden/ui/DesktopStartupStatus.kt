package com.w57736e.walden.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.runtime.SessionTranscript
import com.w57736e.walden.tr

private val terminalEscapes = Regex("""\u001B\[[0-?]*[ -/]*[@-~]|\u001B][^\u0007\u001B]*(?:\u0007|\u001B\\)|[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]""")

@Composable
internal fun BoxScope.DesktopStartupStatus(log: SessionTranscript?, loading: Boolean, overlay: Boolean, timedOut: Boolean = false) {
    if (!loading) return
    val label = MaterialTheme.typography.labelSmall
    val style = label.copy(lineHeight = label.fontSize, platformStyle = PlatformTextStyle(includeFontPadding = false))
    Column(Modifier.align(AbsoluteAlignment.TopLeft).fillMaxWidth().padding(4.dp), horizontalAlignment = AbsoluteAlignment.Left) {
        WorkspaceLoadingIndicator(Modifier.size(32.dp))
        val line = log?.latestLine?.collectAsState()?.value.orEmpty()
        val plain = remember(line) { terminalEscapes.replace(line, "") }
        Text(plain.ifBlank { tr(if (timedOut) R.string.workspace_frame_missing else R.string.workspace_frame_wait) },
            color = MaterialTheme.colorScheme.onSurface, style = style, textAlign = TextAlign.Left, maxLines = 1,
            softWrap = false, overflow = TextOverflow.Ellipsis)
        if (overlay && log != null) StartupTranscript(log, style)
    }
}

@Composable
private fun StartupTranscript(log: SessionTranscript, style: TextStyle) {
    val text by log.text.collectAsState()
    val lines = remember(text) { text.trimEnd('\n', '\r').lines() }
    val scroll = rememberLazyListState()
    LaunchedEffect(lines.size) {
        if (!scroll.isScrollInProgress && lines.isNotEmpty()) scroll.scrollToItem(lines.lastIndex)
    }
    LazyColumn(state = scroll, horizontalAlignment = AbsoluteAlignment.Left) {
        items(lines.size) { index ->
            val line = lines[index]
            Text(remember(line) { terminalEscapes.replace(line, "") }, style = style, color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Left, softWrap = false, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
