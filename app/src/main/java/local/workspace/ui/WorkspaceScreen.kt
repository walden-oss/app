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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import local.workspace.display.GraphicsProbe
import local.workspace.display.DesktopOutput
import local.workspace.display.DesktopInputPort
import local.workspace.model.DisplayPath
import local.workspace.model.ProbePreset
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
    var section by rememberSaveable { mutableStateOf<SettingSection?>(null) }
    var keyboardOpen by rememberSaveable { mutableStateOf(false) }
    var desktop by remember { mutableStateOf<DesktopSession?>(null) }
    if (desktop != null) {
        val current = checkNotNull(desktop)
        val close = { controller.stop(); desktop = null }
        val input = remember(current) { DesktopInputPort() }
        var extraKeys by remember(current) { mutableStateOf(false) }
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
            DesktopOutput(current, input, { extraKeys = !extraKeys }, {
                controller.startDesktop(current)
                started = true
            }) {
                controller.append(it)
                if (!started) controller.message(it)
                desktop = null
            }
            DesktopControls(input, extraKeys, { extraKeys = !extraKeys }, close,
                Modifier.align(Alignment.TopEnd).padding(14.dp))
        }
        return
    }
    if (graphics) {
        BackHandler { graphics = false }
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
        val settingsTwoPane = maxWidth >= if (expanded) 930.dp else 822.dp
        val showSectionBack = page == Page.Settings && section != null && !settingsTwoPane
        val showBack = keyboardOpen || showSectionBack
        fun back() {
            when {
                keyboardOpen -> keyboardOpen = false
                showSectionBack -> section = null
                else -> page = Page.Home
            }
        }
        fun navigate(destination: Page) {
            page = destination
            keyboardOpen = false
        }
        BackHandler(enabled = page != Page.Home, onBack = ::back)
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!showBack) Surface(
                                Modifier.size(32.dp),
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ) {
                                Box(contentAlignment = Alignment.Center) { SettingGlyph(SettingSection.Linux, Modifier.size(20.dp)) }
                            }
                            Text("Wayland Workspace", style = MaterialTheme.typography.titleLarge)
                        }
                    },
                    navigationIcon = {
                        if (showBack) IconButton(onClick = ::back) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            },
            bottomBar = {
                if (!expanded) NavigationBar {
                    Page.entries.forEach { item ->
                        NavigationBarItem(page == item, { navigate(item) }, { Icon(item.icon, null) },
                            label = { Text(item.label) })
                    }
                }
            },
        ) { inset ->
            Row(Modifier.fillMaxSize().padding(inset)) {
                if (expanded) NavigationRail(Modifier.fillMaxHeight()) {
                    Page.entries.forEach { item ->
                        NavigationRailItem(page == item, { navigate(item) }, { Icon(item.icon, null) },
                            label = { Text(item.label) })
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                    val wideContent = keyboardOpen || page == Page.Settings || page == Page.Home
                    key(page, keyboardOpen, if (settingsTwoPane) null else section) {
                        LazyColumn(
                            Modifier.widthIn(max = if (keyboardOpen) 1350.dp else if (wideContent) 1130.dp else 960.dp).fillMaxWidth(),
                            state = rememberLazyListState(),
                            contentPadding = PaddingValues(horizontal = if (expanded) 30.dp else 16.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            item {
                                Text(
                                    when {
                                        keyboardOpen -> "键盘映射"
                                        showSectionBack -> checkNotNull(section).title
                                        else -> page.label
                                    },
                                    style = MaterialTheme.typography.headlineLarge,
                                )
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
                                    Page.Home -> Home(state, controller, { navigate(Page.Containers) }, {
                                        desktop = controller.prepareDesktop()
                                    }) { destination ->
                                        section = destination
                                        navigate(Page.Settings)
                                    }
                                    Page.Containers -> Containers(state, controller)
                                    Page.Settings -> if (keyboardOpen) {
                                        KeyboardEditor(state.settings) { controller.save(it, announce = false) }
                                    } else {
                                        SettingsWorkspace(state, controller, section, settingsTwoPane, { section = it },
                                            { controller.save(it, announce = false) }, { keyboardOpen = true }, { navigate(Page.Debug) })
                                    }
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
}

@Composable
private fun DesktopControls(input: DesktopInputPort, expanded: Boolean, toggle: () -> Unit, close: () -> Unit,
    modifier: Modifier) {
    Surface(modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(19.dp)) {
        Column(Modifier.padding(horizontal = 6.dp)) {
            Row(Modifier.align(Alignment.End)) {
                TextButton(onClick = toggle) { Text(if (expanded) "收起按键" else "快捷键") }
                TextButton(onClick = close) { Text("结束桌面") }
            }
            if (expanded) FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                val keys = listOf("Esc" to 1, "Tab" to 15, "Super" to 125, "←" to 105, "↑" to 103,
                    "↓" to 108, "→" to 106, "Enter" to 28)
                for ((label, code) in keys) TextButton(onClick = { input.tap(code) }) { Text(label) }
                TextButton(onClick = { input.tap(29, 46) }) { Text("Ctrl+C") }
            }
        }
    }
}

@Composable
private fun Home(state: WorkspaceState, controller: WorkspaceController, onContainers: () -> Unit, onDesktop: () -> Unit,
    onSettings: (SettingSection) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = RoundedCornerShape(30.dp)) {
            Row(Modifier.fillMaxWidth().padding(25.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(state.selected?.name ?: "运行 Linux", style = MaterialTheme.typography.headlineMedium)
                    if (state.selected == null) {
                        Text("导入发行版后，可以独立启动桌面或终端。", style = MaterialTheme.typography.bodyLarge)
                        Button(onClick = onContainers) { Text("打开容器管理") }
                    } else {
                        val condition = if (state.running) "会话正在运行" else "可以启动会话"
                        val runtime = if (state.selected.chrootOnly) "仅 Chroot" else state.settings.runtime.label
                        Text("$runtime · $condition", style = MaterialTheme.typography.bodyLarge)
                        if (state.running) FilledTonalButton(onClick = controller::stop) { Text("停止会话") }
                        else FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = onDesktop) { Text("启动 Niri 桌面") }
                            FilledTonalButton(onClick = { controller.start() }) { Text("启动终端") }
                        }
                    }
                }
                Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = .30f), shape = RoundedCornerShape(24.dp)) {
                    Box(Modifier.size(82.dp), contentAlignment = Alignment.Center) { SettingGlyph(SettingSection.Linux, Modifier.size(44.dp)) }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val count = state.settings.keyMap.size + state.settings.androidKeyMap.size
            val display = "${state.settings.refreshHz} Hz · " +
                state.settings.resolution.takeUnless { it == "native" }?.replace("x", " × ").orEmpty().ifBlank { "原生分辨率" }
            val input = if (count == 0) "设置实体键和触控方式" else "$count 条实体键映射"
            if (maxWidth >= 580.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    QuickSetting(SettingSection.Display, display, Modifier.weight(1f), onSettings)
                    QuickSetting(SettingSection.Input, input, Modifier.weight(1f), onSettings)
                }
            } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickSetting(SettingSection.Display, display, Modifier.fillMaxWidth(), onSettings)
                QuickSetting(SettingSection.Input, input, Modifier.fillMaxWidth(), onSettings)
            }
        }
        if (state.running || state.logs.isNotEmpty()) Terminal(state, controller)
    }
}

@Composable
private fun QuickSetting(section: SettingSection, detail: String, modifier: Modifier, onSettings: (SettingSection) -> Unit) {
    Surface(onClick = { onSettings(section) }, modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(23.dp)) {
        Row(Modifier.fillMaxWidth().padding(15.dp), horizontalArrangement = Arrangement.spacedBy(13.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(13.dp)) {
                SettingGlyph(section, Modifier.size(44.dp).padding(10.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(section.title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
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
    var naming by rememberSaveable { mutableStateOf(false) }
    var attaching by rememberSaveable { mutableStateOf(false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { controller.importRootfs(it, name) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsPanel("发行版") {
            if (state.distributions.isEmpty()) {
                Text("导入 ARM64 根文件系统后即可启动 Linux。", style = MaterialTheme.typography.bodyMedium)
            }
            for (distribution in state.distributions) {
                val selected = distribution == state.selected
                Surface(onClick = { controller.select(distribution) }, modifier = Modifier.fillMaxWidth(),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(14.dp)) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SettingGlyph(SettingSection.Linux, Modifier.size(22.dp))
                        Column(Modifier.weight(1f)) {
                            Text(distribution.name, style = MaterialTheme.typography.titleMedium)
                            distribution.release?.let {
                                Text(listOfNotNull(it.label.takeIf { name -> name != distribution.name },
                                    it.target).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            distribution.external?.let {
                                Text("仅 Chroot · ${it.user} · ${it.path}",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (selected) Text("当前使用", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { naming = true }, enabled = !state.importing) { Text("导入发行版") }
                FilledTonalButton(onClick = { attaching = true }, enabled = !state.importing) { Text("连接现有 rootfs") }
            }
            if (state.importing) CircularProgressIndicator()
        }
    }
    if (naming) EditDialog("导入发行版", listOf(EditField("发行版名称", name, "接下来选择 tar 或 tar.gz 文件")),
        { naming = false }, confirmLabel = "选择文件") { (value) ->
        require(value.trim().length in 1..80) { "请输入 1 至 80 个字符" }
        name = value.trim()
        open.launch(arrayOf("*/*"))
    }
    if (attaching) EditDialog("连接现有 rootfs", listOf(
        EditField("发行版名称", "Fedora"),
        EditField("rootfs 路径", "/data/local/fedora-chroot/rootfs", "支持 /data/local 下的 Linux 根文件系统"),
        EditField("Linux 用户名", "w57736e", "使用现有非 root 账号 · 仅 Chroot"),
    ), { attaching = false }, confirmLabel = "连接") { (label, path, user) ->
        controller.attachRootfs(label, path, user)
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
private fun Debug(state: WorkspaceState, controller: WorkspaceController, onGraphics: () -> Unit,
    onGuestPreset: (Int) -> Unit) {
    val importConfig = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(controller::profiles)
    }
    val exportConfig = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(controller::export)
    }
    val exportLog = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let(controller::exportLog)
    }
    var preset by remember(state.settings.retainedProbeProfiles) { mutableStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsPanel("显示探针") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (path in DisplayPath.entries) {
                    FilterChip(state.settings.display == path, onClick = {
                        controller.save(state.settings.copy(display = path), announce = false)
                    }, label = { Text(path.label) })
                }
            }
            Button(onClick = onGraphics, enabled = state.settings.display != DisplayPath.Headless) { Text("运行显示探针") }
        }
        SettingsPanel("配置") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(onClick = { importConfig.launch(arrayOf("application/json", "text/plain")) }) { Text("导入配置") }
                FilledTonalButton(onClick = { exportConfig.launch("workspace.json") }) { Text("导出配置") }
            }
            val profiles = state.settings.retainedProbeProfiles
            if (profiles.isNotEmpty()) {
                Choose("Probe 配置", preset, profiles.indices.toList(), { ProbePreset(profiles[it]).label }) { preset = it }
                val entry = ProbePreset(profiles[preset])
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(onClick = { controller.applyPreset(preset) }) { Text("应用配置") }
                    Button(onClick = {
                        if (entry.isGuest) onGuestPreset(preset) else {
                            controller.applyPreset(preset)
                            onGraphics()
                        }
                    }, enabled = !entry.isGuest || (state.selected != null && !state.running)) { Text("运行配置") }
                }
            }
        }
        SettingsPanel("Shizuku 桥接") {
            Text(state.shizuku, style = MaterialTheme.typography.bodyMedium)
            FilledTonalButton(onClick = controller::shizuku) { Text("连接 Shizuku") }
        }
        if (state.logs.isNotBlank()) SettingsPanel("会话日志") {
            Terminal(state, controller)
            TextButton(onClick = { exportLog.launch("workspace-session.log") }) { Text("导出日志") }
        }
    }
}
