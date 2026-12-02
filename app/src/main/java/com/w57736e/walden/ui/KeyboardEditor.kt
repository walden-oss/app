package com.w57736e.walden.ui

import com.w57736e.walden.R
import com.w57736e.walden.tr

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.w57736e.walden.input.HardwareStroke
import com.w57736e.walden.input.KeyboardLayout
import com.w57736e.walden.input.KeyNamespace
import com.w57736e.walden.input.Keycap
import com.w57736e.walden.input.LocalHardwareInputRouter
import com.w57736e.walden.input.SourceKey
import com.w57736e.walden.model.Settings

private val Board = Color(0xFF1B2437)
private val BoardInk = Color(0xFFE9EEFC)
private val Legend = Color(0xFFABB8D5)
private val Focus = Color(0xFFC2CCFF)
private val Signal = Color(0xFF99E2D2)

@Composable
internal fun KeyboardEditor(settings: Settings, save: (Settings) -> Unit) {
    val router = LocalHardwareInputRouter.current
    var selected by remember { mutableStateOf<SourceKey?>(null) }
    var last by remember { mutableStateOf<HardwareStroke?>(null) }
    var down by remember { mutableStateOf<SourceKey?>(null) }
    var listening by rememberSaveable { mutableStateOf(true) }
    var picking by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(router, listening) {
        val watch = if (listening) router.listen(throughAccessibility = true) { stroke ->
            if (stroke.down && stroke.repeat == 0) {
                last = stroke
                down = stroke.source
                if (!picking) selected = stroke.source
            } else if (!stroke.down && down == stroke.source) {
                down = null
            }
            true
        } else null
        onDispose {
            watch?.close()
            down = null
        }
    }
    BackHandler(enabled = picking) { picking = false }

    val source = selected
    val runtimeBinding = source?.binding(settings)
    val destination = runtimeBinding ?: source?.keycap?.code
    val highlightedOutput = if (picking) destination else down?.binding(settings)
    val mappings = settings.keyMap.map { (from, target) -> SourceKey(KeyNamespace.Evdev, from) to target } +
        settings.androidKeyMap.map { (from, target) -> SourceKey(KeyNamespace.Android, from) to target }

    fun select(cap: Keycap) {
        if (picking && source != null) {
            save(source.bind(settings, cap.code))
            picking = false
        } else {
            selected = cap.source
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Surface(
            color = Board,
            contentColor = BoardInk,
            shape = RoundedCornerShape(28.dp),
            border = BorderStroke(1.dp, Color(0xFF3A4863)),
        ) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (picking) tr(R.string.text_choose_output_key) else tr(R.string.text_ansi_104_key_layout), style = MaterialTheme.typography.titleLarge)
                        Text(
                            if (picking) tr(R.string.text_tap_a_keycap_to_set_the_linux_output)
                            else tr(R.string.text_tap_a_keycap_or_press_the_hardware_key_to_remap),
                            style = MaterialTheme.typography.bodyMedium, color = Legend,
                        )
                    }
                    Surface(
                        color = if (listening) Color(0xFF263E41) else Color(0xFF313A4D),
                        contentColor = if (listening) Signal else Legend,
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Text(if (listening) tr(R.string.text_detecting_keys) else tr(R.string.text_key_detection_paused),
                            Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
                KeyboardBoard(settings, source, down, highlightedOutput, picking, ::select)
                HorizontalDivider(color = Color(0xFF37445C))
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    for (cap in KeyboardLayout.extras) {
                        val binding = cap.source.binding(settings)
                        val selectedCap = source?.keycap == cap
                        KeyFace(cap, selectedCap, down?.keycap == cap, highlightedOutput == cap.code,
                            binding, picking, Modifier.height(39.dp), ::select)
                    }
                }
            }
        }

        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(26.dp)) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr(R.string.text_key_mappings), style = MaterialTheme.typography.titleLarge)
                        val event = last
                        if (event == null) {
                            Text(tr(R.string.text_applies_in_the_linux_desktop), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            if (event.deviceName.isNotBlank()) Text(event.deviceName, style = MaterialTheme.typography.bodyMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (event.physicalCode > 0) MetadataBadge(tr(R.string.text_scan_code_1, event.physicalCode))
                                MetadataBadge(tr(R.string.text_android_keycode, event.androidCode))
                            }
                        }
                    }
                    TextButton(onClick = { listening = !listening }) {
                        Text(if (listening) tr(R.string.text_pause_key_detection) else tr(R.string.text_start_key_detection))
                    }
                }
                if (source != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        KeyAssignment(tr(R.string.text_input), source.keycap?.let { KeyboardLayout.label(it.code) } ?: source.label,
                            Modifier.weight(1f), true)
                        Text("→", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                        val output = when {
                            runtimeBinding != null -> KeyboardLayout.label(runtimeBinding)
                            source.keycap?.system == true -> tr(R.string.text_android_default)
                            destination == null -> tr(R.string.text_default)
                            else -> KeyboardLayout.label(destination)
                        }
                        KeyAssignment(
                            if (picking) tr(R.string.text_choose_an_output_key) else tr(R.string.text_output),
                            output,
                            Modifier.weight(1f), false,
                            action = { picking = !picking },
                        )
                    }
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        if (picking) FilledTonalButton(onClick = { picking = false }) { Text(tr(R.string.text_clear_selection)) }
                        else Button(onClick = { picking = true }) { Text(tr(R.string.text_choose_output_key)) }
                        TextButton(onClick = {
                            save(source.bind(settings, 0))
                            picking = false
                        }, enabled = runtimeBinding != 0) { Text(tr(R.string.text_ignore_this_key)) }
                        TextButton(onClick = {
                            save(source.bind(settings, null))
                            picking = false
                        }, enabled = runtimeBinding != null) { Text(tr(R.string.text_reset_to_default)) }
                    }
                } else {
                    Text(tr(R.string.text_select_a_key_to_set_its_output), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        if (mappings.isNotEmpty()) {
            Column(Modifier.padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(tr(R.string.text_configured_mappings), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((input, target) in mappings) {
                        FilledTonalButton(onClick = { selected = input; picking = false }) {
                            val name = input.keycap?.let { KeyboardLayout.label(it.code) } ?: input.label
                            Text("$name → ${KeyboardLayout.label(target)}")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyboardBoard(
    settings: Settings, selected: SourceKey?, down: SourceKey?, target: Int?, picking: Boolean, onKey: (Keycap) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val unit = (maxWidth / 23f).coerceIn(37.dp, 52.dp)
        val row = (unit * .79f).coerceAtLeast(36.dp)
        val width = unit * 23f
        val scrollNeeded = width > maxWidth
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (scrollNeeded) {
                Text(tr(R.string.text_swipe_sideways_to_view_the_full_layout), color = Legend, style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.height(8.dp))
            }
            Box(Modifier.horizontalScroll(rememberScrollState())) {
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                    Box(Modifier.size(width, row * 6.35f)) {
                        for (cap in KeyboardLayout.ansi) {
                            KeyFace(
                                cap, selected?.keycap == cap, down?.keycap == cap, target == cap.code,
                                cap.source.binding(settings), picking,
                                Modifier.offset(x = unit * cap.x, y = row * cap.y)
                                    .size(unit * cap.width - 4.dp, row * cap.height - 4.dp),
                                onKey,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyFace(
    cap: Keycap, selected: Boolean, pressed: Boolean, destination: Boolean, binding: Int?, picking: Boolean,
    modifier: Modifier, onKey: (Keycap) -> Unit,
) {
    val highlight = selected || pressed || destination
    val background = when {
        pressed -> Signal
        selected -> Focus
        destination -> Color(0xFF446769)
        binding != null -> Color(0xFF3D4C77)
        cap.secondary.isNotEmpty() -> Color(0xFF29364D)
        else -> Color(0xFF303C55)
    }
    val foreground = if (pressed || selected) Color(0xFF17243A) else BoardInk
    val title = KeyboardLayout.label(cap.code)
    val vPadding: Dp = if (cap.system || cap.code == 464) 8.dp else 3.dp
    Surface(
        onClick = { onKey(cap) },
        modifier = modifier.semantics {
            role = Role.Button
            contentDescription = if (picking) tr(R.string.text_output_key_1, title) else tr(R.string.text_key_1, title)
            val states = listOfNotNull(
                if (selected) tr(R.string.text_selected) else null,
                if (pressed) tr(R.string.text_pressed) else null,
                binding?.let { tr(R.string.text_mapped_to_1, KeyboardLayout.label(it)) },
            )
            if (states.isNotEmpty()) stateDescription = states.joinToString("，")
        },
        shape = RoundedCornerShape(7.dp),
        color = background,
        contentColor = foreground,
        border = BorderStroke(1.dp, when {
            highlight -> foreground.copy(alpha = .55f)
            binding != null -> Color(0xFF899DE7)
            else -> Color(0xFF4C5A76)
        }),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Column(
                Modifier.padding(horizontal = if (cap.system || cap.code == 464) 11.dp else 2.dp, vertical = vPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (cap.secondary.isNotEmpty() && binding == null) {
                    Text(cap.secondary, fontSize = 9.sp, lineHeight = 9.sp, color = foreground.copy(alpha = .75f))
                }
                Text(cap.label, fontSize = if (cap.label.length > 7) 10.sp else 12.sp, lineHeight = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Clip,
                    fontFamily = if (cap.label.length < 10) FontFamily.Monospace else FontFamily.Default,
                    fontWeight = FontWeight.SemiBold)
            }
            if (binding != null) Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).size(4.dp)
                    .background(if (selected) Color(0xFF344384) else Signal, RoundedCornerShape(4.dp)),
            )
        }
    }
}

@Composable
private fun KeyAssignment(label: String, value: String, modifier: Modifier, input: Boolean,
    action: (() -> Unit)? = null) {
    val content: @Composable () -> Unit = {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (action != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, tr(R.string.text_change_output))
        }
    }
    val shape = RoundedCornerShape(15.dp)
    if (action == null) Surface(modifier, color = if (input) MaterialTheme.colorScheme.surfaceContainerHigh
        else MaterialTheme.colorScheme.secondaryContainer, shape = shape, content = content)
    else Surface(onClick = action, modifier = modifier, color = MaterialTheme.colorScheme.secondaryContainer,
        shape = shape, content = content)
}
