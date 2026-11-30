package local.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import local.workspace.R
import local.workspace.runtime.ReadinessReport
import local.workspace.tr

internal fun readinessStatus(report: ReadinessReport?) = when {
    report == null || report.checking -> R.string.workspace_checking
    report.authorization -> R.string.workspace_check_authorize
    report.ready -> R.string.text_ready
    else -> R.string.workspace_check_attention
}

@Composable
internal fun ReadinessGlyph(report: ReadinessReport?, modifier: Modifier = Modifier) {
    when {
        report == null || report.checking -> CircularProgressIndicator(modifier, strokeWidth = 2.dp)
        report.ready -> Icon(Icons.Default.Check, null, modifier)
        report.authorization -> Icon(Icons.Default.Info, null, modifier)
        else -> Icon(Icons.Default.Warning, null, modifier)
    }
}

@Composable
internal fun ReadinessDialog(
    container: String, report: ReadinessReport?, lastLaunch: String?,
    refresh: (Boolean) -> Unit, close: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val status = readinessStatus(report)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr(R.string.workspace_check_details)) },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    color = if (status == R.string.workspace_check_attention) colors.errorContainer else colors.primaryContainer,
                    shape = MaterialTheme.shapes.large,
                ) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ReadinessGlyph(report, Modifier.size(24.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(tr(status), style = MaterialTheme.typography.titleMedium)
                            Text(listOfNotNull(container, report?.mode?.label).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                val checks = report?.checks.orEmpty()
                if (checks.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    checks.forEachIndexed { index, check ->
                        val outer = 16.dp
                        val inner = 4.dp
                        val top = if (index == 0) outer else inner
                        val bottom = if (index == checks.lastIndex) outer else inner
                        Surface(color = colors.surfaceContainerHighest,
                            shape = RoundedCornerShape(top, top, bottom, bottom)) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(if (check.passed) Icons.Default.Check else if (check.required) Icons.Default.Warning else Icons.Default.Info,
                                    tr(if (check.passed) R.string.text_ready else R.string.workspace_check_failed),
                                    Modifier.size(18.dp),
                                    tint = when {
                                        check.passed -> colors.primary
                                        check.required -> colors.error
                                        else -> colors.onSurfaceVariant
                                    })
                                Text(check.label, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                report?.detail?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
                if (lastLaunch != null) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(tr(R.string.workspace_check_last_launch), style = MaterialTheme.typography.labelLarge)
                    Text(lastLaunch, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            val authorization = report?.authorization == true
            Button(onClick = { refresh(authorization) }, enabled = report?.checking != true) {
                if (!authorization) Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                Text(tr(if (authorization) R.string.workspace_check_authorize_button else R.string.workspace_check_again),
                    if (authorization) Modifier else Modifier.padding(start = 8.dp))
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.workspace_close)) } },
    )
}
