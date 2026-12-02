package com.w57736e.walden.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.tr

internal data class EditField(val label: String, val initial: String, val hint: String? = null,
    val numeric: Boolean = false, val multiline: Boolean = false, val linkedAccount: Boolean = false)

@Composable
internal fun EditDialog(title: String, fields: List<EditField>, close: () -> Unit,
    confirmLabel: String = tr(R.string.text_save), leadingContent: (@Composable ColumnScope.() -> Unit)? = null,
    submit: (List<String>) -> Unit) {
    val values = remember(fields) { mutableStateListOf<String>().apply { addAll(fields.map(EditField::initial)) } }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                leadingContent?.invoke(this)
                for ((index, field) in fields.withIndex()) {
                    val edit: (String) -> Unit = { values[index] = it; error = null }
                    if (field.linkedAccount) GuestUsernameField(values[index], edit, field.hint, existingAccount = true)
                    else SettingsField(values[index], edit, Modifier.fillMaxWidth(),
                        label = { Text(field.label) },
                        supportingText = field.hint?.let { hint -> { Text(hint) } },
                        keyboardOptions = if (field.numeric) KeyboardOptions(keyboardType = KeyboardType.Number)
                            else KeyboardOptions.Default,
                        singleLine = !field.multiline, minLines = if (field.multiline) 4 else 1, maxLines = if (field.multiline) 8 else 1)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                runCatching { submit(values.toList()) }.onSuccess { close() }.onFailure {
                    error = if (it is NumberFormatException) tr(R.string.text_enter_a_valid_number) else it.localizedMessage ?: tr(R.string.text_check_the_configuration)
                }
            }) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.text_cancel)) } },
    )
}

@Composable
internal fun SettingsPanel(title: String, action: (@Composable () -> Unit)? = null,
                           content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (action == null) Text(title, style = MaterialTheme.typography.titleLarge)
            else Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                action()
            }
            content()
        }
    }
}

@Composable
internal fun SettingAction(title: String, detail: String, modifier: Modifier = Modifier, badge: String? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier.fillMaxWidth(), color = Color.Transparent,
        shape = RoundedCornerShape(11.dp)) {
        Row(Modifier.heightIn(min = 52.dp).padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            badge?.let { MetadataBadge(it) }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, Modifier.size(19.dp))
        }
    }
}

internal val LocalSettingsSwitchIcons = staticCompositionLocalOf { false }

@Composable
internal fun ToggleRow(title: String, detail: String, value: Boolean, badge: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = value, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (detail.isNotEmpty())
                Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            badge?.let { MetadataBadge(it) }
        }
        Switch(value, onCheckedChange = null, thumbContent = if (LocalSettingsSwitchIcons.current) {
            { Icon(if (value) Icons.Default.Check else Icons.Default.Close, null, Modifier.size(SwitchDefaults.IconSize)) }
        } else null)
    }
}

@Composable
internal fun SettingGlyph(section: SettingSection, modifier: Modifier) {
    val color = androidx.compose.material3.LocalContentColor.current
    Canvas(modifier) {
        val unit = size.minDimension / 24
        fun line(x1: Int, y1: Int, x2: Int, y2: Int) {
            drawLine(color, Offset(x1 * unit, y1 * unit), Offset(x2 * unit, y2 * unit), 1.65f * unit, StrokeCap.Round)
        }
        fun outline(x: Int, y: Int, w: Int, h: Int, corners: Float = 2.5f) {
            drawRoundRect(color, Offset(x * unit, y * unit), Size(w * unit, h * unit),
                CornerRadius(corners * unit), style = Stroke(1.65f * unit))
        }
        when (section) {
            SettingSection.Display -> {
                outline(2, 3, 20, 14)
                line(12, 17, 12, 21)
                line(8, 21, 16, 21)
            }
            SettingSection.Input -> {
                outline(2, 5, 20, 14)
                for (x in listOf(6, 10, 14, 18)) {
                    drawCircle(color, .75f * unit, Offset(x * unit, 9 * unit))
                    drawCircle(color, .75f * unit, Offset(x * unit, 12 * unit))
                }
                line(8, 15, 16, 15)
            }
            SettingSection.Linux -> {
                outline(2, 4, 20, 16)
                line(6, 8, 10, 12)
                line(10, 12, 6, 16)
                line(13, 16, 18, 16)
            }
            SettingSection.Devices -> {
                outline(6, 3, 12, 18)
                line(9, 8, 15, 8)
                line(9, 12, 15, 12)
                line(11, 17, 13, 17)
            }
            SettingSection.Appearance -> {
                outline(3, 3, 18, 18, 7f)
                for ((x, y) in listOf(8 to 9, 13 to 7, 16 to 11, 10 to 15, 15 to 17))
                    drawCircle(color, 1.15f * unit, Offset(x * unit, y * unit))
            }
            SettingSection.About -> {
                drawCircle(color, 9 * unit, Offset(12 * unit, 12 * unit), style = Stroke(1.65f * unit))
                drawCircle(color, 1.1f * unit, Offset(12 * unit, 8 * unit))
                line(12, 12, 12, 17)
            }
        }
    }
}
