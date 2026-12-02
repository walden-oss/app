package com.w57736e.walden.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.tr
import com.w57736e.walden.update.AppUpdates

@Composable
internal fun AppUpdatePrompt(updates: AppUpdates, message: (String) -> Unit) {
    val status by updates.state.collectAsState()
    val release = status.release ?: return
    val open = rememberAboutBrowser(message)
    val dismiss = { updates.dismiss(release) }
    AlertDialog(
        onDismissRequest = dismiss,
        icon = { Icon(Icons.Default.Refresh, contentDescription = null) },
        title = { Text(tr(R.string.app_update_available, release.version)) },
        text = { ReleaseNotes(release.notes) },
        dismissButton = {
            TextButton(onClick = { if (open(release.page)) dismiss() }) { Text(tr(R.string.app_update_release_page)) }
        },
        confirmButton = {
            Button(onClick = { if (open(release.download)) dismiss() }) { Text(tr(R.string.app_update_download)) }
        },
    )
}

@Composable
internal fun rememberAboutBrowser(message: (String) -> Unit): (String) -> Boolean {
    val handler = LocalUriHandler.current
    return { url ->
        try {
            handler.openUri(url)
            true
        } catch (_: IllegalArgumentException) {
            message(tr(R.string.about_open_failed))
            false
        }
    }
}

private val headingMarker = Regex("""^#{1,6}\s+""")
private val inlineMarker = Regex("`([^`]+)`|\\*\\*([^*]+)\\*\\*")

@Composable
private fun ReleaseNotes(body: String) {
    val lines = remember(body) { body.lineSequence().map(String::trim).filter(String::isNotEmpty).toList() }
    if (lines.isEmpty()) {
        Text(tr(R.string.app_update_no_notes))
        return
    }
    Column(
        Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (line in lines) {
            val heading = headingMarker.find(line)
            when {
                heading != null -> Text(noteText(line.substring(heading.value.length)),
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                line.startsWith("- ") || line.startsWith("* ") -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("•")
                    Text(noteText(line.drop(2)))
                }
                else -> Text(noteText(line))
            }
        }
    }
}

private fun noteText(line: String) = buildAnnotatedString {
    var cursor = 0
    for (match in inlineMarker.findAll(line)) {
        append(line.substring(cursor, match.range.first))
        val code = match.groups[1]
        val style = if (code != null) SpanStyle(fontFamily = FontFamily.Monospace) else SpanStyle(fontWeight = FontWeight.Bold)
        withStyle(style) { append((code ?: match.groups[2])?.value.orEmpty()) }
        cursor = match.range.last + 1
    }
    append(line.substring(cursor))
}
