package com.w57736e.walden.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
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
    val indicatorSize = 64.dp
    WorkspaceLoadingIndicator(Modifier.align(Alignment.Center).size(indicatorSize))
    if (overlay) {
        if (log != null) StartupTranscript(log, style, Modifier.align(AbsoluteAlignment.TopLeft)
            .fillMaxWidth().fillMaxHeight(.5f).windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(4.dp).padding(bottom = indicatorSize / 2))
    } else {
        Box(Modifier.align(Alignment.BottomCenter).fillMaxHeight(.5f)
            .padding(start = 8.dp, end = 8.dp, top = indicatorSize / 2).widthIn(max = 480.dp)) {
            val line = log?.latestLine?.collectAsState()?.value.orEmpty()
            val plain = remember(line) { terminalEscapes.replace(line, "") }
            Text(plain.ifBlank { tr(if (timedOut) R.string.workspace_frame_missing else R.string.workspace_frame_wait) },
                color = MaterialTheme.colorScheme.onSurface, style = style, textAlign = TextAlign.Center, maxLines = 1,
                softWrap = false, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun StartupTranscript(log: SessionTranscript, style: TextStyle, modifier: Modifier) {
    val text by log.text.collectAsState()
    val lines = remember(text) { text.trimEnd('\n', '\r').lines() }
    val scroll = rememberLazyListState()
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.isScrollInProgress to scroll.canScrollForward }.collect { (moving, forward) ->
            if (moving) follow = !forward
        }
    }
    LaunchedEffect(lines.size) {
        if (follow && lines.isNotEmpty()) scroll.scrollToItem(lines.lastIndex)
    }
    LazyColumn(modifier, state = scroll, horizontalAlignment = AbsoluteAlignment.Left) {
        items(lines.size) { index ->
            val line = lines[index]
            Text(remember(line) { terminalEscapes.replace(line, "") }, style = style, color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Left)
        }
    }
}
