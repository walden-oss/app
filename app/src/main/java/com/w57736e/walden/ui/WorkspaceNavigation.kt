package com.w57736e.walden.ui

import android.os.Bundle
import androidx.compose.runtime.MutableState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable
import com.w57736e.walden.R
import com.w57736e.walden.tr

internal sealed interface WorkspaceRoute : NavKey

@Serializable
internal enum class WorkspaceTab(private val labelId: Int, val icon: ImageVector) : WorkspaceRoute {
    Home(R.string.text_workspace, Icons.Default.Home),
    Containers(R.string.text_containers, Icons.AutoMirrored.Filled.List),
    Settings(R.string.text_settings, Icons.Default.Settings),
    Debug(R.string.text_debug, Icons.Default.Build);

    val label get() = tr(labelId)
}

@Serializable
internal data class SettingsPage(
    val containerId: String? = null,
    val section: SettingSection? = null,
    val detail: SettingDetail? = null,
) : WorkspaceRoute

@Serializable
internal data class FullscreenTerminal(val session: Boolean) : WorkspaceRoute

@Serializable
internal data class DisplayProbePage(val profile: Int?, val started: Long) : WorkspaceRoute

internal val WorkspaceRoute.tab: WorkspaceTab get() = when (this) {
    is WorkspaceTab -> this
    is SettingsPage -> if (containerId == null) WorkspaceTab.Settings else WorkspaceTab.Containers
    is FullscreenTerminal -> WorkspaceTab.Home
    is DisplayProbePage -> WorkspaceTab.Debug
}

internal class WorkspaceNavigation(val backStack: NavBackStack<NavKey>, private val paneSelections: MutableState<Bundle>) {
    fun paneSection(containerId: String?): SettingSection? =
        paneSelections.value.getString(containerId ?: "")?.let { name -> SettingSection.entries.firstOrNull { it.name == name } }

    private fun rememberPaneSection(containerId: String?, section: SettingSection) {
        if (paneSection(containerId) != section) {
            paneSelections.value = Bundle(paneSelections.value).apply { putString(containerId ?: "", section.name) }
        }
    }

    val current: WorkspaceRoute
        get() = backStack.last() as WorkspaceRoute

    fun openTab(tab: WorkspaceTab) {
        while (backStack.size > 1 && backStack.last() != tab) backStack.removeAt(backStack.lastIndex)
        if (current != tab) backStack.add(tab)
    }

    fun openContainer(id: String) {
        openTab(WorkspaceTab.Containers)
        push(SettingsPage(containerId = id))
    }

    fun openSection(containerId: String?, section: SettingSection, twoPane: Boolean) {
        rememberPaneSection(containerId, section)
        if (twoPane) {
            while ((current as? SettingsPage)?.section != null) back()
            return
        }
        val destination = SettingsPage(containerId, section)
        if (current == destination) return
        // Sections are siblings. Details keep the section below them on the stack.
        while ((current as? SettingsPage)?.section != null) back()
        push(destination)
    }

    fun promoteSettingsPane() {
        val page = current as? SettingsPage ?: return
        val section = page.section ?: return
        rememberPaneSection(page.containerId, section)
        backStack.remove(SettingsPage(page.containerId, section))
    }

    fun openDetail(containerId: String?, section: SettingSection, detail: SettingDetail, twoPane: Boolean) {
        val page = current as? SettingsPage
        if (twoPane) rememberPaneSection(containerId, section)
        else if (page == null || page.containerId != containerId || page.section != section) openSection(containerId, section, false)
        push(SettingsPage(containerId, section, detail))
    }

    fun push(route: WorkspaceRoute) {
        if (current != route) backStack.add(route)
    }

    fun back() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }
}
