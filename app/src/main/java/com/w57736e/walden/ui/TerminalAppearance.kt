package com.w57736e.walden.ui

import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.InputChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.WorkspaceState
import com.w57736e.walden.font.WorkspaceFont
import com.w57736e.walden.model.Appearance
import com.w57736e.walden.model.TerminalRenderer
import com.w57736e.walden.model.TerminalColorMode
import com.w57736e.walden.model.TerminalPalette
import com.w57736e.walden.model.TerminalScheme
import com.w57736e.walden.terminal.estimateTerminalRows
import com.w57736e.walden.tr
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

@Composable
internal fun TerminalAppearanceSettings(state: WorkspaceState, controller: WorkspaceController,
                                       homeViewportHeight: Dp, pickFont: () -> Unit) {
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
    val interfaceSize = MaterialTheme.typography.bodyMedium.fontSize.value.roundToInt()
    val textSizes = minOf(Appearance.TerminalTextSizes.first, interfaceSize)..maxOf(Appearance.TerminalTextSizes.last, interfaceSize)
    val storedSize = appearance.terminalFontSizeSp.takeIf { it > 0 } ?: interfaceSize
    var textSize by remember(storedSize) { mutableIntStateOf(storedSize) }
    var homeHeight by remember(appearance.homeTerminalHeightPercent) {
        mutableIntStateOf(appearance.homeTerminalHeightPercent)
    }
    val density = LocalDensity.current
    val typeface = LocalTerminalTypeface.current
    val estimatedRows = remember(homeViewportHeight, homeHeight, textSize, density, typeface) {
        estimateTerminalRows(homeViewportHeight * (homeHeight / 100f), typeface, textSize.sp, density)
    }
    val fonts = state.fonts.filter { it.monospace }
    val selection = selected?.id ?: if (appearance.terminalColors == TerminalColorMode.Classic) "classic" else "monet"

    @Composable fun Colors(modifier: Modifier) {
        TerminalStyleCard(tr(R.string.terminal_colors_mode), modifier) {
            var manage by rememberSaveable { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TerminalStyleSelect(selection, listOf("classic", "monet") + appearance.terminalSchemes.map { it.id },
                    ::schemeLabel, Modifier.weight(1f)) { id ->
                    controller.saveAppearance(when (id) {
                        "classic" -> appearance.copy(terminalColors = TerminalColorMode.Classic)
                        "monet" -> appearance.copy(terminalColors = TerminalColorMode.Monet)
                        else -> appearance.copy(terminalColors = TerminalColorMode.Custom, activeTerminalScheme = id)
                    })
                }
                Box {
                    FilledTonalIconButton(onClick = { manage = true }) {
                        Icon(Icons.Default.MoreVert, tr(R.string.terminal_scheme_actions))
                    }
                    DropdownMenu(expanded = manage, onDismissRequest = { manage = false }) {
                        DropdownMenuItem(text = { Text(tr(R.string.terminal_scheme_new)) },
                            leadingIcon = { Icon(Icons.Default.Add, null) }, onClick = {
                                manage = false
                                edit(TerminalScheme(UUID.randomUUID().toString(), "", active))
                            })
                        if (selected != null) {
                            DropdownMenuItem(text = { Text(tr(R.string.terminal_scheme_edit)) },
                                leadingIcon = { Icon(Icons.Default.Edit, null) },
                                onClick = { manage = false; edit(selected) })
                            DropdownMenuItem(text = { Text(tr(R.string.terminal_scheme_delete)) },
                                leadingIcon = { Icon(Icons.Default.Delete, null) },
                                onClick = { manage = false; removing = selected.id })
                        }
                    }
                }
            }
            TextButton(onClick = { online = true }) { Text(tr(R.string.appearance_online_schemes)) }
        }
    }

    @Composable fun Fonts(modifier: Modifier) {
        TerminalStyleCard(tr(R.string.terminal_font_order), modifier) {
            TerminalFontChain(appearance.terminalFonts, fonts) {
                controller.saveAppearance(appearance.copy(terminalFonts = it))
            }
            val enabled = appearance.terminalFonts.size < Appearance.MaxTerminalFonts && state.fontProgress == null
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { fontPicker = true }, enabled = enabled) { Text(tr(R.string.font_download_nerd)) }
                TextButton(onClick = pickFont, enabled = enabled) { Text(tr(R.string.font_import)) }
            }
        }
    }

    SettingsPanel(tr(R.string.terminal_appearance)) {
        CompositionLocalProvider(LocalTerminalFontSize provides textSize.sp) {
            TerminalPreview(active, LocalTerminalTypeface.current)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= (540 * LocalDensity.current.fontScale).dp) {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Colors(Modifier.weight(1f).fillMaxHeight())
                    Fonts(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Colors(Modifier.fillMaxWidth())
                    Fonts(Modifier.fillMaxWidth())
                }
            }
        }
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TerminalStyleSlider(tr(R.string.terminal_font_size), textSize, textSizes,
                    tr(R.string.terminal_font_size_sp, textSize), { textSize = it }) {
                    val value = if (textSize == interfaceSize) 0 else textSize
                    if (value != appearance.terminalFontSizeSp)
                        controller.saveAppearance(appearance.copy(terminalFontSizeSp = value))
                }
                TerminalStyleSlider(tr(R.string.terminal_home_height), homeHeight, Appearance.TerminalHeightPercent,
                    tr(R.string.terminal_height_estimate, homeHeight, estimatedRows), { homeHeight = it },
                    step = Appearance.TerminalHeightStep) {
                    if (homeHeight != appearance.homeTerminalHeightPercent)
                        controller.saveAppearance(appearance.copy(homeTerminalHeightPercent = homeHeight))
                }
                Text(tr(R.string.terminal_renderer), style = MaterialTheme.typography.titleSmall)
                ChoiceGroup(TerminalRenderer.entries, appearance.terminalRenderer, {
                    controller.saveAppearance(appearance.copy(terminalRenderer = it))
                }) { mode ->
                    Text(tr(if (mode == TerminalRenderer.Canvas) R.string.terminal_renderer_canvas else R.string.terminal_renderer_gles))
                }
                ToggleRow(tr(R.string.terminal_avoid_cutout), "", appearance.terminalAvoidCutout) {
                    controller.saveAppearance(appearance.copy(terminalAvoidCutout = it))
                }
                ToggleRow(tr(R.string.terminal_remember_zoom), tr(R.string.terminal_remember_zoom_detail),
                    appearance.rememberTerminalZoom) {
                    controller.saveAppearance(appearance.copy(rememberTerminalZoom = it))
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

@Composable
private fun TerminalFontChain(chain: List<String>, installed: List<WorkspaceFont>, save: (List<String>) -> Unit) {
    val fonts = installed.associateBy { it.id }
    val available = installed.filter { it.id !in chain }
    var picking by remember { mutableStateOf(false) }

    FlowRow(Modifier.heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically) {
        if (chain.isEmpty()) Text(tr(R.string.font_system_default),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        for ((index, id) in chain.withIndex()) key(id) {
            var options by remember { mutableStateOf(false) }
            Box {
                val label = fonts[id]?.label ?: tr(R.string.terminal_font_unavailable)
                InputChip(selected = options, onClick = { options = true }, label = {
                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }, trailingIcon = { Icon(Icons.Default.MoreVert, null, Modifier.size(16.dp)) })
                DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                    fun move(offset: Int) {
                        options = false
                        save(chain.toMutableList().apply { removeAt(index); add(index + offset, id) })
                    }
                    if (index > 0) DropdownMenuItem(text = { Text(tr(R.string.terminal_font_move_earlier)) },
                        onClick = { move(-1) })
                    if (index < chain.lastIndex) DropdownMenuItem(text = { Text(tr(R.string.terminal_font_move_later)) },
                        onClick = { move(1) })
                    DropdownMenuItem(text = { Text(tr(R.string.terminal_font_remove)) },
                        onClick = { options = false; save(chain.filterNot { it == id }) })
                }
            }
        }
        if (available.isNotEmpty() && chain.size < Appearance.MaxTerminalFonts) Box {
            AssistChip(onClick = { picking = true }, label = { Text(tr(R.string.terminal_font_add)) },
                leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(18.dp)) })
            DropdownMenu(expanded = picking, onDismissRequest = { picking = false }) {
                for (font in available) DropdownMenuItem(text = { Text(font.label) }, onClick = {
                    picking = false
                    save(chain + font.id)
                })
            }
        }
    }
}

@Composable
private fun TerminalStyleCard(title: String, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 2.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

@Composable
private fun TerminalStyleSelect(
    selected: String, options: List<String>, label: (String) -> String, modifier: Modifier, select: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        FilledTonalButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp)) {
            Text(label(selected), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Default.ArrowDropDown, null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (option in options) DropdownMenuItem(
                text = { Text(label(option)) },
                trailingIcon = if (option == selected) ({ Icon(Icons.Default.Check, tr(R.string.text_active)) }) else null,
                onClick = {
                    open = false
                    if (option != selected) select(option)
                })
        }
    }
}

@Composable
private fun TerminalStyleSlider(
    title: String, value: Int, range: IntRange, formatted: String, change: (Int) -> Unit,
    step: Int = 1, finish: () -> Unit,
) {
    val intervals = (range.last - range.first) / step
    val fraction = (value - range.first).toFloat() / (range.last - range.first)
    val slider = remember(range, step) { SliderState(value = fraction, steps = intervals - 1) }
    SideEffect { if (slider.value != fraction) slider.value = fraction }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(formatted, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
        Slider(state = slider, onValueChange = {
            slider.value = it
            change(range.first + (it * intervals).roundToInt() * step)
        }, modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = title
            stateDescription = formatted
        }, onValueChangeFinished = finish)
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
                it.text = "❯  ~/workspace   \uE0B0  \uF120  \uF126  \uF07C   Aa 0O 1Il  中文 日本語 한글"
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
            SettingsField(name, { input -> name = input.filterNot(Char::isISOControl).take(60) },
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
            SettingsField(hex, { input ->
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
