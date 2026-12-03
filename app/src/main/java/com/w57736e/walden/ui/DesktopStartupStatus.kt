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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.tr
import kotlinx.coroutines.flow.StateFlow

private val terminalEscapes = Regex("""\u001B\[[0-?]*[ -/]*[@-~]|\u001B][^\u0007\u001B]*(?:\u0007|\u001B\\)|[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]""")

@Composable
internal fun BoxScope.DesktopStartupStatus(log: StateFlow<String>?, loading: Boolean, overlay: Boolean, timedOut: Boolean = false) {
    if (!loading && !overlay) return
    val text = log?.collectAsState()?.value.orEmpty()
    val lines = remember(text) {
        terminalEscapes.replace(text.takeLast(8192), "").lineSequence().map(String::trim)
            .filter(String::isNotEmpty).toList().takeLast(8)
    }
    if (loading) Surface(Modifier.align(Alignment.Center).padding(12.dp).widthIn(max = 440.dp),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WorkspaceLoadingIndicator(Modifier.size(32.dp))
            Text(lines.lastOrNull() ?: tr(if (timedOut) R.string.workspace_frame_missing else R.string.workspace_frame_wait),
                style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    if (overlay && lines.isNotEmpty()) {
        val recent = if (loading) lines.dropLast(1) else lines
        if (recent.isNotEmpty()) Text(recent.joinToString("\n"), Modifier.align(Alignment.TopStart).padding(12.dp),
            color = Color.White, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace,
                shadow = Shadow(color = Color.Black, blurRadius = 4f)), maxLines = 8, overflow = TextOverflow.Ellipsis)
    }
}
