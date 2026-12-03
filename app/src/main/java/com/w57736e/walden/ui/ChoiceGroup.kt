package com.w57736e.walden.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val launcherButtonSpacing = 6.dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun <T> ChoiceGroup(
    options: List<T>,
    selected: T?,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    widthWeight: (T) -> Float = { 1f },
    accessibleLabel: ((T) -> String)? = null,
    selectWhenActive: Boolean = false,
    spacing: Dp = ButtonGroupDefaults.ConnectedSpaceBetween,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    content: @Composable (T) -> Unit,
) {
    val anchors = remember(options) { SelectionAnchors() }
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val groupCorner = 30.dp
    Box(modifier.then(anchors.group()).clip(RoundedCornerShape(groupCorner)).selectableGroup()) {
        SlidingSelection(anchors, options.indexOf(selected), options.size, colors.primaryContainer, groupCorner,
            itemColor = colors.secondaryContainer, itemCorner = 7.dp, replaceItemBackground = true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
            options.forEachIndexed { index, option ->
                val active = option == selected
                val weight = animateFloatAsState(widthWeight(option), motion.fastSpatialSpec(), label = "Button width")
                ToggleButton(checked = active, onCheckedChange = { if (it || selectWhenActive) onSelect(option) },
                    modifier = Modifier.weight(weight.value.coerceAtLeast(.01f)).heightIn(min = 48.dp)
                        .then(anchors.item(index)).semantics {
                            role = Role.RadioButton
                            accessibleLabel?.let { contentDescription = it(option) }
                        },
                    shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    colors = ToggleButtonDefaults.colors(containerColor = Color.Transparent,
                        checkedContainerColor = Color.Transparent, contentColor = colors.onSecondaryContainer,
                        checkedContentColor = colors.onPrimaryContainer),
                    elevation = null,
                    contentPadding = contentPadding,
                ) { content(option) }
            }
        }
    }
}
