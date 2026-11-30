package local.workspace.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.bridge.BridgeKind
import local.workspace.display.GraphicsProbe
import local.workspace.display.DesktopOutput
import local.workspace.model.DisplayPath
import local.workspace.model.ProbePreset
import local.workspace.model.RuntimeMode
import local.workspace.model.Settings
import local.workspace.model.TouchMode
import local.workspace.runtime.DesktopSession

private enum class Page(val label: String, val icon: ImageVector) {
    Home("工作台", Icons.Default.Home), Containers("容器", Icons.AutoMirrored.Filled.List),
    Settings("设置", Icons.Default.Settings), Debug("调试", Icons.Default.Build)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceScreen(state: WorkspaceState, controller: WorkspaceController) {
    var page by rememberSaveable { mutableStateOf(Page.Home) }
    var graphics by rememberSaveable { mutableStateOf(false) }
    var desktop by remember { mutableStateOf<DesktopSession?>(null) }
    if (desktop != null) {
        val current = checkNotNull(desktop)
        val close = { controller.stop(); desktop = null }
        var started by remember(current) { mutableStateOf(false) }
        LaunchedEffect(started, state.running) {
            if (started && !state.running) desktop = null
        }
        androidx.compose.runtime.DisposableEffect(current) {
            onDispose {
                controller.stop()
                runCatching { current.close() }
            }
        }
        BackHandler(onBack = close)
        Box(Modifier.fillMaxSize()) {
            DesktopOutput(current, {
                controller.startDesktop(current)
                started = true
            }) {
                controller.message(it)
                desktop = null
            }
            TextButton(onClick = close, Modifier.align(Alignment.TopEnd).padding(18.dp)) { Text("结束桌面") }
        }
        return
    }
    BackHandler(enabled = graphics || page != Page.Home) {
        if (graphics) graphics = false else page = Page.Home
    }
    if (graphics) {
        Box(Modifier.fillMaxSize()) {
            GraphicsProbe(state.settings, controller::append) {
                controller.message(it)
                graphics = false
            }
            TextButton(onClick = { graphics = false }, Modifier.align(Alignment.TopEnd).padding(36.dp)) {
                Text("停止显示探针")
            }
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val expanded = maxWidth >= 840.dp
        Scaffold(
            topBar = { TopAppBar(title = { Text("Wayland Workspace") }) },
            bottomBar = {
                if (!expanded) NavigationBar {
                    Page.entries.forEach { item ->
                        NavigationBarItem(page == item, { page = item }, { Icon(item.icon, null) },
                            label = { Text(item.label) })
                    }
                }
            },
        ) { inset ->
            Row(Modifier.fillMaxSize().padding(inset)) {
                if (expanded) NavigationRail(Modifier.fillMaxHeight()) {
                    Page.entries.forEach { item ->
                        NavigationRailItem(page == item, { page = item }, { Icon(item.icon, null) },
                            label = { Text(item.label) })
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                    LazyColumn(
                        Modifier.widthIn(max = 920.dp).fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        item {
                            Text(page.label, style = MaterialTheme.typography.headlineLarge)
                        }
                        state.status?.let { status ->
                            item {
                                Surface(color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = MaterialTheme.shapes.large) {
                                    Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(status, Modifier.weight(1f))
                                        TextButton(onClick = { controller.message(null) }) { Text("关闭") }
                                    }
                                }
                            }
                        }
                        item {
                            when (page) {
                                Page.Home -> Home(state, controller, { page = Page.Containers }) {
                                    desktop = controller.prepareDesktop()
                                }
                                Page.Containers -> Containers(state, controller)
                                Page.Settings -> EditSettings(state.settings, controller)
                                Page.Debug -> Debug(state, controller, { graphics = true }) { index ->
                                    desktop = controller.prepareDesktop(index)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Home(state: WorkspaceState, controller: WorkspaceController, onContainers: () -> Unit, onDesktop: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(state.selected?.name ?: "导入 Linux 根文件系统", style = MaterialTheme.typography.headlineSmall)
                if (state.selected == null) {
                    Button(onClick = onContainers) { Text("打开容器管理") }
                } else {
                    Text("${state.settings.runtime.label} · ${state.settings.display.label}")
                    if (state.running) FilledTonalButton(onClick = controller::stop) { Text("停止会话") }
                    else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = onDesktop) { Text("启动 Niri 桌面") }
                        FilledTonalButton(onClick = { controller.start() }) { Text("启动终端") }
                    }
                }
            }
        }
        if (state.running || state.logs.isNotEmpty()) Terminal(state, controller)
    }
}

@Composable
private fun Terminal(state: WorkspaceState, controller: WorkspaceController) {
    var input by rememberSaveable { mutableStateOf("") }
    val scroll = rememberScrollState()
    LaunchedEffect(state.logs.length) { scroll.scrollTo(scroll.maxValue) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SelectionContainer {
                Text(state.logs, Modifier.fillMaxWidth().height(210.dp).verticalScroll(scroll),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            }
            if (state.running) Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(input, { input = it }, Modifier.weight(1f), label = { Text("命令") }, singleLine = true)
                TextButton(onClick = { controller.send(input); input = "" }, enabled = input.isNotBlank()) { Text("发送") }
            }
        }
    }
}

@Composable
private fun Containers(state: WorkspaceState, controller: WorkspaceController) {
    var name by rememberSaveable { mutableStateOf("") }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { controller.importRootfs(it, name) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (distribution in state.distributions) {
            Card(onClick = { controller.select(distribution) }, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(distribution.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (distribution == state.selected) Text("当前使用")
                }
            }
        }
        OutlinedTextField(name, { name = it }, label = { Text("新发行版名称") }, singleLine = true)
        Button(onClick = { open.launch(arrayOf("*/*")) }, enabled = !state.importing && name.isNotBlank()) {
            Text("导入 rootfs（tar / tar.gz）")
        }
        if (state.importing) CircularProgressIndicator()
    }
}

@Composable
private fun EditSettings(settings: Settings, controller: WorkspaceController) {
    var draft by remember(settings) { mutableStateOf(settings) }
    var refresh by remember(settings) { mutableStateOf(settings.refreshHz.toString()) }
    var cap by remember(settings) { mutableStateOf(settings.frameCapHz.toString()) }
    var buffers by remember(settings) { mutableStateOf(settings.buffers.toString()) }
    var modeId by remember(settings) { mutableStateOf(settings.displayModeId.toString()) }
    var seconds by remember(settings) { mutableStateOf(settings.benchmarkSeconds.toString()) }
    var statistics by remember(settings) { mutableStateOf(settings.statisticsSeconds.toString()) }
    var keys by remember(settings) { mutableStateOf(settings.keyMap.entries.joinToString("\n") { "${it.key}=${it.value}" }) }
    var env by remember(settings) { mutableStateOf(settings.guestEnvironment.entries.joinToString("\n") { "${it.key}=${it.value}" }) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Choose("运行方式", draft.runtime, RuntimeMode.entries, { it.label }) { draft = draft.copy(runtime = it) }
        Choose("显示路径", draft.display, DisplayPath.entries, { it.label }) { draft = draft.copy(display = it) }
        OutlinedTextField(draft.resolution, { draft = draft.copy(resolution = it) },
            label = { Text("分辨率") }, supportingText = { Text("native 或 1920x1280") }, singleLine = true)
        OutlinedTextField(refresh, { refresh = it }, label = { Text("刷新率 Hz") }, singleLine = true)
        OutlinedTextField(cap, { cap = it }, label = { Text("帧率上限 Hz，0 跟随刷新率") }, singleLine = true)
        OutlinedTextField(buffers, { buffers = it }, label = { Text("请求缓冲数") }, singleLine = true)
        OutlinedTextField(modeId, { modeId = it }, label = { Text("Android 显示模式 ID，0 自动") }, singleLine = true)
        OutlinedTextField(seconds, { seconds = it }, label = { Text("探针时长（秒）") }, singleLine = true)
        OutlinedTextField(statistics, { statistics = it }, label = { Text("帧统计间隔（秒），0 关闭") }, singleLine = true)
        Option("异步栅栏", draft.acquireFence) { draft = draft.copy(acquireFence = it) }
        Option("全屏", draft.fullscreen) { draft = draft.copy(fullscreen = it) }
        Option("请求 Android HDR 显示模式", draft.hdr) { draft = draft.copy(hdr = it) }
        Choose("触控模式", draft.touch, TouchMode.entries, { it.label }) { draft = draft.copy(touch = it) }
        OutlinedTextField(keys, { keys = it }, label = { Text("硬件扫描码映射") },
            supportingText = { Text("每行一个 原码=目标码，目标 0 用于忽略") })
        Text("Fedora 桌面", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(draft.guestHome, { draft = draft.copy(guestHome = it) }, label = { Text("客体家目录") })
        OutlinedTextField(draft.niriProgram, { draft = draft.copy(niriProgram = it) }, label = { Text("Niri 可执行文件") })
        OutlinedTextField(draft.niriConfig, { draft = draft.copy(niriConfig = it) }, label = { Text("Niri 配置（留空使用内置配置）") })
        Option("内置 Niri 配置启动 Noctalia", draft.startNoctalia) { draft = draft.copy(startNoctalia = it) }
        OutlinedTextField(draft.panvkIcd, { draft = draft.copy(panvkIcd = it) }, label = { Text("PanVK ICD 文件") })
        OutlinedTextField(draft.mesaEglVendor, { draft = draft.copy(mesaEglVendor = it) }, label = { Text("Mesa EGL vendor 文件") })
        Option("Fedora 桌面使用 AHB 直显", draft.desktopAhb) { draft = draft.copy(desktopAhb = it) }
        Option("内层 Wayland 使用 DMA heap", draft.nestedDmaHeap) { draft = draft.copy(nestedDmaHeap = it) }
        OutlinedTextField(env, { env = it }, label = { Text("客体环境变量") },
            supportingText = { Text("每行一个 NAME=VALUE") })
        Button(onClick = {
            runCatching {
                val mapping = keys.lineSequence().filter(String::isNotBlank).associate {
                    val sides = it.split('=', limit = 2)
                    require(sides.size == 2) { "检查扫描码映射" }
                    sides[0].trim().toInt() to sides[1].trim().toInt()
                }
                val variables = env.lineSequence().filter(String::isNotBlank).associate {
                    val sides = it.split('=', limit = 2)
                    require(sides.size == 2) { "检查客体环境变量" }
                    sides[0].trim() to sides[1]
                }
                draft.copy(refreshHz = refresh.toInt(), frameCapHz = cap.toInt(), buffers = buffers.toInt(),
                    keyMap = mapping, displayModeId = modeId.toInt(), benchmarkSeconds = seconds.toInt(),
                    statisticsSeconds = statistics.toInt(), guestEnvironment = variables)
            }.onSuccess(controller::save).onFailure { controller.message(it.localizedMessage) }
        }) { Text("保存设置") }
    }
}

@Composable
private fun <T> Choose(label: String, selected: T, items: List<T>, title: (T) -> String, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Box {
            FilledTonalButton(onClick = { open = true }) { Text(title(selected)) }
            DropdownMenu(open, { open = false }) {
                for (item in items) {
                    DropdownMenuItem(text = { Text(title(item)) }, onClick = { select(item); open = false })
                }
            }
        }
    }
}

@Composable
private fun Option(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, onChange)
    }
}

@Composable
private fun Debug(state: WorkspaceState, controller: WorkspaceController, onGraphics: () -> Unit,
    onGuestPreset: (Int) -> Unit) {
    val importConfig = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(controller::profiles)
    }
    val exportConfig = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(controller::export)
    }
    var preset by remember(state.settings.retainedProbeProfiles) { mutableStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Choose("显示探针", state.settings.display, DisplayPath.entries, { it.label }) {
            controller.save(state.settings.copy(display = it))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onGraphics, enabled = state.settings.display != DisplayPath.Headless) { Text("运行显示探针") }
            FilledTonalButton(onClick = controller::shizuku) { Text("连接 Shizuku") }
            Text(state.shizuku)
        }
        Row {
            TextButton(onClick = { importConfig.launch(arrayOf("application/json", "text/plain")) }) { Text("导入配置") }
            TextButton(onClick = { exportConfig.launch("workspace.json") }) { Text("导出配置") }
        }
        val profiles = state.settings.retainedProbeProfiles
        if (profiles.isNotEmpty()) {
            Choose("导入的 Probe 配置", preset, profiles.indices.toList(), { ProbePreset(profiles[it]).label }) { preset = it }
            val entry = ProbePreset(profiles[preset])
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(onClick = { controller.applyPreset(preset) }) { Text("应用配置") }
                Button(onClick = {
                    if (entry.isGuest) onGuestPreset(preset) else {
                        controller.applyPreset(preset)
                        onGraphics()
                    }
                }, enabled = !entry.isGuest || (state.selected != null && !state.running)) { Text("运行配置") }
            }
        }
        Text("设备桥接", style = MaterialTheme.typography.titleMedium)
        Text(BridgeKind.entries.joinToString(" · ") { it.label })
        if (state.logs.isNotBlank()) Terminal(state, controller)
    }
}
