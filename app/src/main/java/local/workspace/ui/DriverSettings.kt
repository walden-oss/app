package local.workspace.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import local.workspace.WorkspaceController
import local.workspace.WorkspaceState
import local.workspace.driver.MesaDepot
import local.workspace.driver.MesaGpu

@Composable
internal fun DriverSettings(state: WorkspaceState, controller: WorkspaceController) {
    val drivers = state.drivers
    val selected = state.settings.mesaPackage
    val ready = drivers.progress == null
    var gpu by remember { mutableStateOf(MesaGpu.PanVk) }
    val detected = state.selected?.release?.target
    var manualTarget by remember(state.selected?.id) { mutableStateOf<String?>(null) }
    val family = drivers.releases.filter { it.gpu == gpu }
    val newest = family.firstOrNull()?.tag
    val latestTargets = family.filter { it.tag == newest }.map { it.target }.toSet()
    val targets = (latestTargets +
        drivers.installed.filter { it.gpu == gpu }.map { it.target } +
        state.distributions.mapNotNull { it.release?.target }).filter(MesaDepot::validTarget).distinct().sorted()
    val target = manualTarget ?: detected ?: targets.firstOrNull().orEmpty()
    var visible by remember(gpu, target) { mutableIntStateOf(6) }
    var archiveTargets by remember(gpu) { mutableStateOf(false) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null) controller.importDriver(file, target, gpu)
    }
    LaunchedEffect(Unit) {
        if (drivers.releases.isEmpty() && drivers.error == null) controller.refreshDrivers()
        controller.detectRootfs()
    }

    SettingsPanel("当前发行版 · ${state.selected?.name ?: "未选择"}") {
        state.selected?.release?.let { Text("${it.label} · ${it.target ?: "无匹配 ABI"}", style = MaterialTheme.typography.bodySmall) }
        FilterChip(selected.isEmpty(), { controller.save(state.settings.copy(mesaPackage = ""), announce = false) },
            label = { Text("客体现有驱动") }, enabled = state.selected != null)
        for (item in drivers.installed) {
            FilterChip(selected == item.id, { controller.save(state.settings.copy(mesaPackage = item.id), announce = false) },
                label = { Text("${item.label} · ${item.target}") },
                enabled = state.selected != null && (detected == null || detected == item.target))
        }
        if (selected.isNotEmpty() && drivers.installed.none { it.id == selected })
            Text("已选驱动在本地缓存中缺失", color = MaterialTheme.colorScheme.error)
        Text("切换在下次桌面启动时生效。LFDev 上游 ICD 使用标准 Wayland 输出。",
            style = MaterialTheme.typography.bodySmall)
    }

    SettingsPanel("LFDev 发布") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (kind in MesaGpu.entries) FilterChip(gpu == kind, { gpu = kind }, label = { Text(kind.label) })
        }
        if (newest != null) Text("最新发布 · $newest", style = MaterialTheme.typography.bodySmall)
        Text("发行版 ABI", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (detected != null) FilterChip(manualTarget == null, { manualTarget = null },
                label = { Text("自动 · $detected") })
            for (name in targets.filterNot { it == detected }) {
                FilterChip(target == name, { manualTarget = name }, label = { Text(name) })
            }
        }
        val olderTargets = family.map { it.target }.toSet().minus(targets).sorted()
        if (olderTargets.isNotEmpty()) {
            TextButton(onClick = { archiveTargets = !archiveTargets }) {
                Text(if (archiveTargets) "收起历史发行版" else "显示历史发行版")
            }
            if (archiveTargets) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (name in olderTargets) FilterChip(target == name, { manualTarget = name }, label = { Text(name) })
            }
        }
        val relevant = family.filter { it.target == target }
        for (release in relevant.take(visible)) {
            HorizontalDivider()
            Text(release.tag, style = MaterialTheme.typography.titleSmall)
            Text("${release.target} · ${release.bytes / (1024 * 1024)} MiB",
                style = MaterialTheme.typography.bodySmall)
            val downloaded = drivers.installed.any { it.id == release.digest }
            TextButton(onClick = { controller.downloadDriver(release) }, enabled = ready && !downloaded) {
                Text(if (downloaded) "已缓存" else "下载并校验")
            }
        }
        if (relevant.size > visible) TextButton(onClick = { visible += 8 }) { Text("显示更多版本") }
        if (drivers.nextPage != null) TextButton(onClick = { controller.olderDrivers() }, enabled = ready) {
            Text("加载更早发布")
        }
        if (ready && relevant.isEmpty() && drivers.releases.isNotEmpty())
            Text("没有匹配的发布，仍可导入对应的本地归档。", style = MaterialTheme.typography.bodySmall)
        if (!ready) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(checkNotNull(drivers.progress))
        }
        drivers.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = {
                controller.detectRootfs()
                controller.refreshDrivers()
            }, enabled = ready) { Text("检查更新") }
            TextButton(onClick = { import.launch(arrayOf("*/*")) },
                enabled = ready && MesaDepot.validTarget(target)) { Text("导入本地 tar.gz") }
        }
    }
}
