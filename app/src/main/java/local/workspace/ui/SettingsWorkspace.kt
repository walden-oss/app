package local.workspace.ui

import android.content.Intent
import android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.model.DisplayPath
import local.workspace.model.RuntimeMode
import local.workspace.model.Settings
import local.workspace.model.TouchMode
import local.workspace.input.DesktopKeyService

internal enum class SettingSection(val title: String, val summary: String) {
    Display("显示与渲染", "分辨率、刷新率与缓冲"),
    Input("键盘与触控", "实体键映射、触屏行为"),
    Linux("Linux 会话", "运行方式、Niri 与驱动"),
    Drivers("驱动包", "LFDev 发布、下载与切换"),
    Devices("设备桥接", "Android 状态、音频与相机"),
    Diagnostics("诊断", "显示探针与帧统计"),
}

@Composable
internal fun SettingsWorkspace(
    state: WorkspaceState,
    controller: WorkspaceController,
    section: SettingSection?,
    twoPane: Boolean,
    onSection: (SettingSection) -> Unit,
    onSave: (Settings) -> Unit,
    onKeyboard: () -> Unit,
    onDebug: () -> Unit,
) {
    if (twoPane) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Top) {
            SectionMenu(section ?: SettingSection.Display, onSection, Modifier.width(228.dp))
            SettingsDetail(state, controller, section ?: SettingSection.Display, onSave, onKeyboard, onDebug,
                Modifier.weight(1f))
        }
    } else if (section == null) {
        SectionMenu(null, onSection, Modifier.fillMaxWidth())
    } else {
        SettingsDetail(state, controller, section, onSave, onKeyboard, onDebug, Modifier.fillMaxWidth())
    }
}

@Composable
private fun SectionMenu(selected: SettingSection?, select: (SettingSection) -> Unit, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (section in SettingSection.entries) {
            val active = selected == section
            Surface(onClick = { select(section) }, shape = RoundedCornerShape(17.dp),
                color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface) {
                Row(Modifier.fillMaxWidth().padding(13.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingGlyph(section, Modifier.size(23.dp))
                    Column(Modifier.weight(1f)) {
                        Text(section.title, style = MaterialTheme.typography.titleSmall)
                        Text(section.summary, style = MaterialTheme.typography.labelSmall)
                    }
                    if (!active) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsDetail(
    state: WorkspaceState, controller: WorkspaceController, section: SettingSection, save: (Settings) -> Unit,
    keyboard: () -> Unit, debug: () -> Unit, modifier: Modifier,
) {
    val settings = state.settings
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        when (section) {
            SettingSection.Display -> DisplaySettings(settings, save)
            SettingSection.Input -> InputSettings(settings, save, keyboard)
            SettingSection.Linux -> LinuxSettings(settings, save)
            SettingSection.Drivers -> DriverSettings(state, controller)
            SettingSection.Devices -> DeviceSettings(settings.devices, state.shizuku, controller::shizuku) {
                save(settings.copy(devices = it))
            }
            SettingSection.Diagnostics -> DiagnosticSettings(settings, save, debug)
        }
    }
}

@Composable
private fun DisplaySettings(settings: Settings, save: (Settings) -> Unit) {
    var dialogue by remember { mutableStateOf<DisplayDialog?>(null) }
    SettingsPanel("桌面输出") {
        DisplayPreview(settings)
        Text("客体分辨率", style = MaterialTheme.typography.titleSmall)
        val presets = listOf("native" to "原生", "1920x1280" to "1920 × 1280", "2560x1708" to "2560 × 1708")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, title) in presets) {
                FilterChip(settings.resolution == value, onClick = { save(settings.copy(resolution = value)) },
                    label = { Text(title) })
            }
            FilterChip(presets.none { it.first == settings.resolution }, onClick = { dialogue = DisplayDialog.Resolution },
                label = { Text("自定义") })
        }
        Text("刷新率", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val rates = listOf(60, 90, 120, 144)
            for (rate in rates) {
                FilterChip(settings.refreshHz == rate, onClick = { save(settings.copy(refreshHz = rate)) },
                    label = { Text("$rate Hz") })
            }
            FilterChip(settings.refreshHz !in rates, onClick = { dialogue = DisplayDialog.Refresh },
                label = { Text("自定义") })
        }
    }
    SettingsPanel("显示行为") {
        ToggleRow("全屏", "进入桌面时隐藏 Android 系统栏", settings.fullscreen) {
            save(settings.copy(fullscreen = it))
        }
        HorizontalDivider()
        ToggleRow("HDR 显示模式", "请求 Android 为此窗口使用 HDR 模式", settings.hdr) {
            save(settings.copy(hdr = it))
        }
        HorizontalDivider()
        SettingAction("缓冲与显示模式", "${settings.buffers} 个缓冲 · " +
            if (settings.frameCapHz == 0) "跟随刷新率" else "上限 ${settings.frameCapHz} Hz",
            onClick = { dialogue = DisplayDialog.Buffers })
    }
    when (dialogue) {
        DisplayDialog.Resolution -> EditDialog("自定义分辨率",
            listOf(EditField("宽 × 高", settings.resolution, "例如 1920x1280，或输入 native")),
            { dialogue = null }) { (value) ->
            settings.copy(resolution = value.trim().lowercase().replace("×", "x").replace(" ", "")).validate().also(save)
        }
        DisplayDialog.Refresh -> EditDialog("自定义刷新率",
            listOf(EditField("刷新率（Hz）", settings.refreshHz.toString(), numeric = true)), { dialogue = null }) { (value) ->
            settings.copy(refreshHz = value.toInt()).validate().also(save)
        }
        DisplayDialog.Buffers -> EditDialog("缓冲与显示模式",
            listOf(
                EditField("帧率上限（Hz）", settings.frameCapHz.toString(), "0 跟随刷新率", numeric = true),
                EditField("缓冲数量", settings.buffers.toString(), "2–8", numeric = true),
                EditField("Android 显示模式 ID", settings.displayModeId.toString(), "0 由系统选择", numeric = true),
            ), { dialogue = null }) { (cap, buffers, mode) ->
            settings.copy(frameCapHz = cap.toInt(), buffers = buffers.toInt(), displayModeId = mode.toInt()).validate().also(save)
        }
        null -> Unit
    }
}

private enum class DisplayDialog { Resolution, Refresh, Buffers }

@Composable
private fun DisplayPreview(settings: Settings) {
    val view = LocalView.current
    val native = view.display?.mode?.let { it.physicalWidth to it.physicalHeight } ?: (1920 to 1280)
    val (width, height) = settings.dimensions ?: native
    val ratio = (width.toFloat() / height).coerceIn(.66f, 3.2f)
    val palette = MaterialTheme.colorScheme
    Surface(
        color = palette.primaryContainer,
        contentColor = palette.onPrimaryContainer,
        shape = RoundedCornerShape(22.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("$width × $height", style = MaterialTheme.typography.headlineSmall)
                Text("${settings.refreshHz} Hz · " + if (settings.dimensions == null) "原生分辨率" else "客体分辨率",
                    style = MaterialTheme.typography.bodyMedium)
            }
            BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                val screenWidth = minOf(maxWidth, 112.dp * ratio)
                Surface(
                    Modifier.width(screenWidth).aspectRatio(ratio),
                    shape = RoundedCornerShape(12.dp),
                    color = palette.surface,
                ) {
                    Box(Modifier.padding(5.dp).background(palette.secondaryContainer, RoundedCornerShape(8.dp))) {
                        Row(Modifier.fillMaxWidth().padding(7.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.weight(2f).height(6.dp).background(palette.primary, RoundedCornerShape(3.dp)))
                            Spacer(Modifier.weight(1f))
                            Box(Modifier.weight(.45f).height(6.dp).background(palette.tertiary, RoundedCornerShape(3.dp)))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InputSettings(settings: Settings, save: (Settings) -> Unit, keyboard: () -> Unit) {
    val count = settings.keyMap.size + settings.androidKeyMap.size
    Surface(onClick = keyboard, color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer, shape = RoundedCornerShape(24.dp)) {
        Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            SettingGlyph(SettingSection.Input, Modifier.size(34.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("键盘映射", style = MaterialTheme.typography.titleLarge)
                Text(if (count == 0) "检测和重新映射实体键、音量键" else "$count 条自定义映射",
                    style = MaterialTheme.typography.bodyMedium)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
    SettingsPanel("触控方式") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (mode in TouchMode.entries) {
                FilterChip(mode == settings.touch, onClick = { save(settings.copy(touch = mode)) },
                    label = { Text(mode.label) })
            }
        }
        Text(when (settings.touch) {
            TouchMode.Direct -> "将多点触控事件发送到 Linux 桌面。"
            TouchMode.Pointer -> "触摸位置对应指针位置。轻触点击，长按拖动，双指滚动。"
            TouchMode.Disabled -> "触屏不会驱动桌面，鼠标与触控板仍可使用。"
            TouchMode.Trackpad -> "单指相对移动，双指滚动，双指或三指轻触触发右键或中键。"
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SettingsPanel("实体键快捷键") { AccessibilityKeyboardSetting() }
}

@Composable
private fun AccessibilityKeyboardSetting() {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    fun enabled(): Boolean = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any {
        it.resolveInfo.serviceInfo.packageName == context.packageName &&
            it.resolveInfo.serviceInfo.name == DesktopKeyService::class.java.name
    }
    var granted by remember(manager) { mutableStateOf(enabled()) }
    DisposableEffect(manager) {
        val observer = AccessibilityManager.AccessibilityServicesStateChangeListener { granted = enabled() }
        manager.addAccessibilityServicesStateChangeListener(context.mainExecutor, observer)
        onDispose { manager.removeAccessibilityServicesStateChangeListener(observer) }
    }
    SettingAction(if (granted) "无障碍键盘转发已启用" else "设置无障碍键盘转发",
        "桌面或键盘映射窗口获得焦点时接收 Android 提供的实体键") {
        context.startActivity(Intent(ACTION_ACCESSIBILITY_SETTINGS))
    }
}

private enum class LinuxDialog { Niri, Driver, Environment }

@Composable
private fun LinuxSettings(settings: Settings, save: (Settings) -> Unit) {
    var dialogue by remember { mutableStateOf<LinuxDialog?>(null) }
    SettingsPanel("容器运行方式") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (mode in RuntimeMode.entries) {
                FilterChip(mode == settings.runtime, onClick = { save(settings.copy(runtime = mode)) },
                    label = { Text(mode.label) })
            }
        }
        Text(when (settings.runtime) {
            RuntimeMode.Auto -> "优先使用 Chroot，无法启动时回落到 PRoot。"
            RuntimeMode.Chroot -> "使用已授权的 Root 启动独立挂载空间。"
            RuntimeMode.PRoot -> "以 Android 应用身份运行，无需 Root。"
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SettingsPanel("Fedora 桌面") {
        SettingAction("Niri 程序与配置", if (settings.niriConfig.isEmpty()) "使用内置 KDL" else settings.niriConfig,
            onClick = { dialogue = LinuxDialog.Niri })
        HorizontalDivider()
        ToggleRow("启动 Noctalia", "适用于内置 Niri 配置", settings.startNoctalia) {
            save(settings.copy(startNoctalia = it))
        }
        HorizontalDivider()
        SettingAction("环境变量", "${settings.guestEnvironment.size} 个自定义变量",
            onClick = { dialogue = LinuxDialog.Environment })
    }
    SettingsPanel("图形驱动") {
        SettingAction("Mesa 驱动文件", settings.panvkIcd.ifEmpty { "使用软件渲染" },
            onClick = { dialogue = LinuxDialog.Driver })
        HorizontalDivider()
        ToggleRow("AHB 直显", "对兼容的 PanVK WSI 交换链启用", settings.desktopAhb) {
            save(settings.copy(desktopAhb = it))
        }
        ToggleRow("异步获取栅栏", "在驱动支持时异步交帧", settings.acquireFence) {
            save(settings.copy(acquireFence = it))
        }
        ToggleRow("内层 DMA heap", "允许嵌套 Wayland 使用指定的分配设备", settings.nestedDmaHeap) {
            save(settings.copy(nestedDmaHeap = it))
        }
    }
    when (dialogue) {
        LinuxDialog.Niri -> EditDialog("Niri 程序与配置", listOf(
            EditField("客体家目录", settings.guestHome),
            EditField("Niri 可执行文件", settings.niriProgram),
            EditField("Niri KDL", settings.niriConfig, "留空使用内置配置"),
        ), { dialogue = null }) { (home, program, config) ->
            settings.copy(guestHome = home.trim(), niriProgram = program.trim(), niriConfig = config.trim()).validate().also(save)
        }
        LinuxDialog.Driver -> EditDialog("Mesa 驱动文件", listOf(
            EditField("PanVK ICD 文件", settings.panvkIcd, "客体绝对路径，留空使用软件渲染"),
            EditField("Mesa EGL vendor 文件", settings.mesaEglVendor, "可选的客体绝对路径"),
        ), { dialogue = null }) { (icd, egl) ->
            settings.copy(panvkIcd = icd.trim(), mesaEglVendor = egl.trim()).validate().also(save)
        }
        LinuxDialog.Environment -> EditDialog("客体环境变量", listOf(EditField("环境变量",
            settings.guestEnvironment.entries.joinToString("\n") { "${it.key}=${it.value}" },
            "每行一个 NAME=VALUE", multiline = true)), { dialogue = null }) { (text) ->
            val variables = text.lineSequence().filter(String::isNotBlank).associate { line ->
                val sides = line.split('=', limit = 2)
                require(sides.size == 2) { "每行应包含变量名和一个等号" }
                sides[0].trim() to sides[1]
            }
            settings.copy(guestEnvironment = variables).validate().also(save)
        }
        null -> Unit
    }
}

@Composable
private fun DiagnosticSettings(settings: Settings, save: (Settings) -> Unit, debug: () -> Unit) {
    var advanced by remember { mutableStateOf(false) }
    SettingsPanel("显示诊断") {
        Text("使用的后端", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (item in DisplayPath.entries) {
                FilterChip(item == settings.display, onClick = { save(settings.copy(display = item)) },
                    label = { Text(item.label) })
            }
        }
        SettingAction("探针时长与日志", "${settings.benchmarkSeconds} 秒 · " +
            if (settings.statisticsSeconds == 0) "帧统计关闭" else "每 ${settings.statisticsSeconds} 秒记录",
            onClick = { advanced = true })
        HorizontalDivider()
        SettingAction("打开调试工作台", "运行探针、管理配置或者连接 Shizuku", onClick = debug)
    }
    if (advanced) EditDialog("探针时长与日志", listOf(
        EditField("探针时长（秒）", settings.benchmarkSeconds.toString(), numeric = true),
        EditField("帧统计间隔（秒）", settings.statisticsSeconds.toString(), "0 关闭", numeric = true),
    ), { advanced = false }) { (seconds, interval) ->
        settings.copy(benchmarkSeconds = seconds.toInt(), statisticsSeconds = interval.toInt()).validate().also(save)
    }
}

internal data class EditField(val label: String, val initial: String, val hint: String? = null,
    val numeric: Boolean = false, val multiline: Boolean = false)

@Composable
internal fun EditDialog(title: String, fields: List<EditField>, close: () -> Unit,
    confirmLabel: String = "保存", submit: (List<String>) -> Unit) {
    val values = remember(fields) { mutableStateListOf<String>().apply { addAll(fields.map(EditField::initial)) } }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((index, field) in fields.withIndex()) {
                    OutlinedTextField(values[index], { values[index] = it; error = null }, Modifier.fillMaxWidth(),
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
                    error = if (it is NumberFormatException) "请输入有效数字" else it.localizedMessage ?: "请检查配置"
                }
            }) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
internal fun SettingsPanel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
internal fun SettingAction(title: String, detail: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier.fillMaxWidth(), color = Color.Transparent,
        shape = RoundedCornerShape(11.dp)) {
        Row(Modifier.heightIn(min = 52.dp).padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, Modifier.size(19.dp))
        }
    }
}

@Composable
internal fun ToggleRow(title: String, detail: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Switch(value, onChange)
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
            SettingSection.Drivers -> {
                outline(4, 4, 16, 16)
                outline(8, 8, 8, 8, 1f)
                for (position in 8..16 step 4) {
                    line(2, position, 4, position)
                    line(20, position, 22, position)
                    line(position, 2, position, 4)
                    line(position, 20, position, 22)
                }
            }
            SettingSection.Devices -> {
                outline(6, 3, 12, 18)
                line(9, 8, 15, 8)
                line(9, 12, 15, 12)
                line(11, 17, 13, 17)
            }
            SettingSection.Diagnostics -> {
                line(2, 14, 6, 14)
                line(6, 14, 9, 6)
                line(9, 6, 13, 18)
                line(13, 18, 17, 11)
                line(17, 11, 22, 11)
            }
        }
    }
}
