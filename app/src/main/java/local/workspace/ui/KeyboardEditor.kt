package local.workspace.ui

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
import local.workspace.input.HardwareStroke
import local.workspace.input.KeyboardLayout
import local.workspace.input.KeyNamespace
import local.workspace.input.Keycap
import local.workspace.input.LocalHardwareInputRouter
import local.workspace.input.SourceKey
import local.workspace.model.Settings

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
                        Text(if (picking) "选择输出键" else "ANSI 104 键", style = MaterialTheme.typography.titleLarge)
                        Text(
                            if (picking) "点击任意键帽，将它设为 Linux 输出"
                            else "点击键帽，或按下要映射的实体键",
                            style = MaterialTheme.typography.bodyMedium, color = Legend,
                        )
                    }
                    Surface(
                        color = if (listening) Color(0xFF263E41) else Color(0xFF313A4D),
                        contentColor = if (listening) Signal else Legend,
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Text(if (listening) "检测开启" else "检测暂停",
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
                        Text("按键映射", style = MaterialTheme.typography.titleLarge)
                        Text(
                            last?.let { event ->
                                val scan = if (event.physicalCode > 0) "扫描码 ${event.physicalCode} · " else ""
                                val device = event.deviceName.takeIf(String::isNotBlank)?.plus(" · ").orEmpty()
                                "$device${scan}Android 键码 ${event.androidCode}"
                            } ?: "映射会在 Linux 桌面生效",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { listening = !listening }) {
                        Text(if (listening) "暂停检测" else "开启检测")
                    }
                }
                if (source != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        KeyAssignment("输入", source.keycap?.let { KeyboardLayout.label(it.code) } ?: source.label,
                            Modifier.weight(1f), true)
                        Text("→", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                        val output = when {
                            runtimeBinding != null -> KeyboardLayout.label(runtimeBinding)
                            source.keycap?.system == true -> "Android 默认"
                            destination == null -> "默认"
                            else -> KeyboardLayout.label(destination)
                        }
                        KeyAssignment(
                            if (picking) "在布局中选择输出" else "输出",
                            output,
                            Modifier.weight(1f), false,
                            action = { picking = !picking },
                        )
                    }
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        if (picking) FilledTonalButton(onClick = { picking = false }) { Text("取消选择") }
                        else Button(onClick = { picking = true }) { Text("选择输出键") }
                        TextButton(onClick = {
                            save(source.bind(settings, 0))
                            picking = false
                        }, enabled = runtimeBinding != 0) { Text("忽略此键") }
                        TextButton(onClick = {
                            save(source.bind(settings, null))
                            picking = false
                        }, enabled = runtimeBinding != null) { Text("恢复默认") }
                    }
                } else {
                    Text("选中一个键即可设置输出", color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        if (mappings.isNotEmpty()) {
            Column(Modifier.padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("已配置的映射", style = MaterialTheme.typography.titleMedium)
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
                Text("左右滑动查看完整布局", color = Legend, style = MaterialTheme.typography.labelSmall)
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
            contentDescription = if (picking) "输出键 $title" else "按键 $title"
            val states = listOfNotNull(
                if (selected) "选中" else null,
                if (pressed) "按下" else null,
                binding?.let { "映射至 ${KeyboardLayout.label(it)}" },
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
            if (action != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "更改输出")
        }
    }
    val shape = RoundedCornerShape(15.dp)
    if (action == null) Surface(modifier, color = if (input) MaterialTheme.colorScheme.surfaceContainerHigh
        else MaterialTheme.colorScheme.secondaryContainer, shape = shape, content = content)
    else Surface(onClick = action, modifier = modifier, color = MaterialTheme.colorScheme.secondaryContainer,
        shape = shape, content = content)
}
