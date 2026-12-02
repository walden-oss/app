package com.w57736e.walden.ui

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun workspacePageMotion(motion: MotionScheme, direction: Int, travel: Float = .16f): ContentTransform =
    (slideInHorizontally(motion.defaultSpatialSpec()) { (direction * it * travel).roundToInt() } +
        fadeIn(motion.defaultEffectsSpec())) togetherWith
        (slideOutHorizontally(motion.defaultSpatialSpec()) { (-direction * it * travel).roundToInt() } +
            fadeOut(motion.fastEffectsSpec()))

@Composable
internal fun WorkspaceBottomNavigation(tab: WorkspaceTab, open: (WorkspaceTab) -> Unit, modifier: Modifier = Modifier) {
    val anchors = remember { SelectionAnchors() }
    val items = WorkspaceTab.entries
    Box(modifier.fillMaxWidth().then(anchors.group()).background(NavigationBarDefaults.containerColor)) {
        SlidingSelection(anchors, tab.ordinal, items.size, MaterialTheme.colorScheme.secondaryContainer, 20.dp)
        NavigationBar(containerColor = Color.Transparent) {
            for (entry in items) {
                NavigationBarItem(selected = entry == tab, onClick = { open(entry) },
                    icon = { Icon(entry.icon, null, anchors.item(entry.ordinal, 64.dp, 32.dp)) },
                    label = { Text(entry.label, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(indicatorColor = Color.Transparent))
            }
        }
    }
}

@Composable
internal fun WorkspaceRail(tab: WorkspaceTab, open: (WorkspaceTab) -> Unit) {
    val anchors = remember { SelectionAnchors() }
    val items = WorkspaceTab.entries
    Box(Modifier.fillMaxHeight().then(anchors.group()).background(NavigationRailDefaults.ContainerColor)) {
        SlidingSelection(anchors, tab.ordinal, items.size, MaterialTheme.colorScheme.secondaryContainer, 20.dp)
        NavigationRail(Modifier.fillMaxHeight(), containerColor = Color.Transparent) {
            for (entry in items) {
                NavigationRailItem(selected = entry == tab, onClick = { open(entry) },
                    icon = { Icon(entry.icon, null, anchors.item(entry.ordinal, 56.dp, 32.dp)) },
                    label = { Text(entry.label, maxLines = 1) },
                    colors = NavigationRailItemDefaults.colors(indicatorColor = Color.Transparent))
            }
        }
    }
}
