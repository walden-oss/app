package local.workspace.ui

import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import local.workspace.R
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.model.TerminalColorMode
import local.workspace.model.TerminalPalette
import local.workspace.model.TerminalScheme
import local.workspace.tr
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

@Composable
internal fun TerminalAppearanceSettings(state: WorkspaceState, controller: WorkspaceController, pickFont: () -> Unit) {
    val appearance = state.appearance
    val active = LocalTerminalPalette.current
    val selected = appearance.selectedScheme()?.takeIf { appearance.terminalColors == TerminalColorMode.Custom }
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var online by rememberSaveable { mutableStateOf(false) }
    var fontPicker by rememberSaveable { mutableStateOf(false) }

    fun edit(scheme: TerminalScheme) { draft = scheme.encode().toString() }
    fun schemeLabel(id: String): String = when (id) {
        "classic" -> tr(R.string.terminal_colors_classic)
        "monet" -> tr(R.string.terminal_colors_monet)
        else -> appearance.terminalSchemes.first { it.id == id }.displayName
    }
    SettingsPanel(tr(R.string.terminal_appearance)) {
        TerminalPreview(active, LocalTerminalTypeface.current)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val selection = selected?.id ?: if (appearance.terminalColors == TerminalColorMode.Classic) "classic" else "monet"
                CatalogSelect(tr(R.string.terminal_colors_mode), selection,
                    listOf("classic", "monet") + appearance.terminalSchemes.map { it.id }, ::schemeLabel) { id ->
                    controller.saveAppearance(when (id) {
                        "classic" -> appearance.copy(terminalColors = TerminalColorMode.Classic)
                        "monet" -> appearance.copy(terminalColors = TerminalColorMode.Monet)
                        else -> appearance.copy(terminalColors = TerminalColorMode.Custom, activeTerminalScheme = id)
                    })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { edit(TerminalScheme(UUID.randomUUID().toString(), "", active)) }) {
                        Icon(Icons.Default.Add, tr(R.string.terminal_scheme_new))
                    }
                    if (selected != null) {
                        IconButton(onClick = { edit(selected) }) { Icon(Icons.Default.Edit, tr(R.string.terminal_scheme_edit)) }
                        IconButton(onClick = { removing = selected.id }) { Icon(Icons.Default.Delete, tr(R.string.terminal_scheme_delete)) }
                    }
                    TextButton(onClick = { online = true }) { Text(tr(R.string.appearance_online_schemes)) }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val fonts = state.fonts.filter { it.monospace }
                CatalogSelect(tr(R.string.font_terminal), appearance.terminalFont, listOf("") + fonts.map { it.id },
                    { id -> fonts.firstOrNull { it.id == id }?.label ?: tr(R.string.font_system_default) }) {
                    controller.saveAppearance(appearance.copy(terminalFont = it))
                }
                val sizes = (listOf(0, appearance.terminalFontSizeSp) + (10..24 step 2)).distinct().sorted()
                CatalogSelect(tr(R.string.terminal_font_size), appearance.terminalFontSizeSp, sizes, {
                    if (it == 0) tr(R.string.terminal_font_size_follow_interface) else "$it sp"
                }) { controller.saveAppearance(appearance.copy(terminalFontSizeSp = it)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = { fontPicker = true }) { Text(tr(R.string.font_download_nerd)) }
                    TextButton(onClick = pickFont, enabled = state.fontProgress == null) { Text(tr(R.string.font_import)) }
                }
            }
        }
    }
    if (online) OnlineSchemeDialog(controller, { online = false }) { name, palette ->
        online = false
        edit(TerminalScheme(UUID.randomUUID().toString(), name, palette))
    }
    if (fontPicker) NerdFontDialog(state, controller) { fontPicker = false }
    val editor = remember(draft) {
        draft?.let { raw ->
            val json = JSONObject(raw)
            TerminalScheme(json.getString("id"), json.getString("name"), TerminalPalette.decode(json.getJSONObject("palette")))
        }
    }
    if (editor != null) TerminalSchemeEditor(editor,
        appearance.terminalSchemes.any { it.id == editor.id },
        appearance.terminalSchemes.filter { it.id != editor.id }.map { it.displayName },
        close = { draft = null }) {
        controller.saveAppearance(appearance.saveScheme(it))
        draft = null
    }
    removing?.let { id ->
        appearance.terminalSchemes.firstOrNull { it.id == id }?.let { scheme ->
            AlertDialog(onDismissRequest = { removing = null },
                title = { Text(tr(R.string.terminal_scheme_delete)) },
                text = { Text(scheme.displayName) },
                confirmButton = { TextButton(onClick = {
                    controller.saveAppearance(appearance.deleteScheme(id))
                    removing = null
                }) { Text(tr(R.string.appearance_delete)) } },
                dismissButton = { TextButton(onClick = { removing = null }) { Text(tr(R.string.text_cancel)) } })
        }
    }
}

internal val TerminalScheme.displayName: String
    get() = name.ifBlank { tr(R.string.terminal_colors_custom) }

@Composable
internal fun TerminalPreview(palette: TerminalPalette, typeface: Typeface, modifier: Modifier = Modifier) {
    val sizePx = with(LocalDensity.current) { LocalTerminalFontSize.current.toPx() }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        color = Color(palette.background), contentColor = Color(palette.foreground)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            AndroidView(factory = { android.widget.TextView(it) }, modifier = Modifier.fillMaxWidth(), update = {
                it.text = "❯  ~/workspace   \uE0B0  \uF120  \uF126  \uF07C   Aa 0O 1Il  => != =="
                it.typeface = typeface
                it.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sizePx)
                it.setTextColor(palette.foreground)
                it.setSingleLine(true)
                it.ellipsize = android.text.TextUtils.TruncateAt.END
            })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PreviewAnsi(palette, 0, Modifier.weight(1f))
                PreviewAnsi(palette, 8, Modifier.weight(1f))
            }
            ColorStrip(colorCube, tr(R.string.terminal_color_cube))
            ColorStrip(grayRamp, tr(R.string.terminal_color_gray))
        }
    }
}

@Composable
private fun PreviewAnsi(palette: TerminalPalette, start: Int, modifier: Modifier = Modifier) {
    Row(modifier.clip(RoundedCornerShape(7.dp)), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
        for (i in start until start + 8) {
            val color = Color(palette.ansi[i])
            Box(Modifier.weight(1f).height(24.dp).background(color)
                .semantics { contentDescription = tr(R.string.terminal_color_ansi, i) },
                contentAlignment = Alignment.Center) {
                Text(i.toString(), color = color.swatchInk(), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun ColorStrip(colors: List<Color>, label: String) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).semantics { contentDescription = label }) {
        for (color in colors) Box(Modifier.weight(1f).height(8.dp).background(color))
    }
}

private val colorCube = List(36) { index ->
    val red = index / 6 * 51
    Color(red, index % 6 * 51, 255 - red)
}
private val grayRamp = (0..23).map { val shade = it * 255 / 23; Color(shade, shade, shade) }

@Composable
private fun TerminalSchemeEditor(initial: TerminalScheme, existing: Boolean, names: List<String>,
    close: () -> Unit, save: (TerminalScheme) -> Unit) {
    var name by rememberSaveable(initial.id) { mutableStateOf(initial.name.ifBlank { if (existing) initial.displayName else "" }) }
    var packed by rememberSaveable(initial.id) { mutableStateOf(initial.palette.encode().toString()) }
    val palette = remember(packed) { TerminalPalette.decode(JSONObject(packed)) }
    var editing by rememberSaveable(initial.id) { mutableStateOf<Int?>(null) }
    val trimmed = name.trim()
    val duplicate = names.any { it.equals(trimmed, ignoreCase = true) }
    AppearanceDialog(tr(if (existing) R.string.terminal_scheme_edit else R.string.terminal_scheme_new), close,
        actions = {
            TextButton(onClick = close) { Text(tr(R.string.text_cancel)) }
            FilledTonalButton(onClick = { save(initial.copy(name = trimmed, palette = palette)) },
                enabled = trimmed.isNotEmpty() && !duplicate) { Text(tr(R.string.text_save)) }
        }) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TerminalPreview(palette, LocalTerminalTypeface.current)
            OutlinedTextField(name, { input -> name = input.filterNot(Char::isISOControl).take(60) },
                Modifier.fillMaxWidth(), label = { Text(tr(R.string.terminal_scheme_name)) }, singleLine = true,
                isError = duplicate, supportingText = if (duplicate) { { Text(tr(R.string.terminal_scheme_duplicate)) } } else null)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val labels = listOf(R.string.terminal_color_foreground, R.string.terminal_color_background, R.string.terminal_color_cursor)
                labels.forEachIndexed { i, label -> ColorButton(palette.colors()[i], tr(label)) { editing = i } }
            }
            for ((row, offset) in listOf(R.string.terminal_ansi_normal to 0, R.string.terminal_ansi_bright to 8)) {
                Text(tr(row), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (index in offset until offset + 8) {
                        ColorButton(palette.ansi[index], tr(ansiNames[index % 8]), tr(R.string.terminal_color_ansi, index)) {
                            editing = index + 3
                        }
                    }
                }
            }
        }
    }
    editing?.let { index ->
        val role = when (index) {
            0 -> tr(R.string.terminal_color_foreground)
            1 -> tr(R.string.terminal_color_background)
            2 -> tr(R.string.terminal_color_cursor)
            else -> tr(R.string.terminal_color_ansi, index - 3)
        }
        TerminalColorPicker(role, palette.colors()[index], { editing = null }) {
            packed = palette.withColor(index, it).encode().toString()
            editing = null
        }
    }
}

private val ansiNames = listOf(R.string.terminal_ansi_black, R.string.terminal_ansi_red, R.string.terminal_ansi_green,
    R.string.terminal_ansi_yellow, R.string.terminal_ansi_blue, R.string.terminal_ansi_magenta,
    R.string.terminal_ansi_cyan, R.string.terminal_ansi_white)

@Composable
private fun ColorButton(value: Int, label: String, description: String = label, onClick: () -> Unit) {
    val color = Color(value)
    Surface(onClick = onClick, color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.semantics { contentDescription = description }) {
        Row(Modifier.height(48.dp).padding(horizontal = 9.dp), horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(16.dp).clip(RoundedCornerShape(5.dp)).background(color))
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun TerminalColorPicker(role: String, initial: Int, close: () -> Unit, save: (Int) -> Unit) {
    var hex by rememberSaveable(role) { mutableStateOf(colorHex(initial)) }
    val seed = remember(role) { hsv(TerminalPalette.parseHex(hex) ?: initial) }
    val hue = remember(role) { SliderState(value = seed[0] / 360f) }
    val saturation = remember(role) { SliderState(value = seed[1]) }
    val brightness = remember(role) { SliderState(value = seed[2]) }
    val parsed = TerminalPalette.parseHex(hex)
    fun slide(state: SliderState, value: Float) {
        state.value = value
        hex = colorHex(android.graphics.Color.HSVToColor(floatArrayOf(hue.value * 359.9f, saturation.value, brightness.value)))
    }
    AlertDialog(onDismissRequest = close, title = { Text(role) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(10.dp))
                .background(Color(parsed ?: initial)))
            OutlinedTextField(hex, { input ->
                hex = input.take(7)
                TerminalPalette.parseHex(hex)?.let { value ->
                    val current = hsv(value)
                    hue.value = current[0] / 360f
                    saturation.value = current[1]
                    brightness.value = current[2]
                }
            }, Modifier.fillMaxWidth(), label = { Text(tr(R.string.terminal_color_hex)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                singleLine = true, isError = parsed == null)
            Text(tr(R.string.terminal_color_hue), style = MaterialTheme.typography.labelMedium)
            Slider(state = hue, onValueChange = { slide(hue, it) })
            Text(tr(R.string.terminal_color_saturation), style = MaterialTheme.typography.labelMedium)
            Slider(state = saturation, onValueChange = { slide(saturation, it) })
            Text(tr(R.string.terminal_color_value), style = MaterialTheme.typography.labelMedium)
            Slider(state = brightness, onValueChange = { slide(brightness, it) })
        }
    }, confirmButton = { TextButton(onClick = { parsed?.let(save) }, enabled = parsed != null) { Text(tr(R.string.text_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(tr(R.string.text_cancel)) } })
}

private fun hsv(color: Int) = FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) }
private fun colorHex(color: Int) = String.format(Locale.ROOT, "#%06X", color and 0xffffff)
private fun Color.swatchInk(): Color = if (luminance() > .179f) Color.Black else Color.White
