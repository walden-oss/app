package com.w57736e.walden.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.model.RuntimeMode
import com.w57736e.walden.tr

internal fun RuntimeMode.detail() = tr(when (this) {
    RuntimeMode.Auto -> if (RuntimeMode.Chroot.available) R.string.text_starts_with_chroot_and_falls_back_to_proot
        else R.string.text_runs_with_the_android_app_s_credentials
    RuntimeMode.Chroot -> R.string.text_starts_an_isolated_mount_namespace_with_authorized_root
    RuntimeMode.PRoot -> R.string.text_runs_with_the_android_app_s_credentials
    RuntimeMode.Experimental -> R.string.workspace_runtime_experimental_description
})

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RuntimePicker(
    selected: RuntimeMode?,
    label: String = tr(R.string.text_container_runtime),
    inherited: RuntimeMode = RuntimeMode.Auto,
    useGlobal: (() -> Unit)? = null,
    choose: (RuntimeMode) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.labelMedium)
        val effective = selected ?: inherited
        val motion = MaterialTheme.motionScheme
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val modes = RuntimeMode.entries.filter(RuntimeMode::available)
            val density = LocalDensity.current
            val measure = rememberTextMeasurer()
            val labelStyle = MaterialTheme.typography.labelLarge
            val labelWidth = modes.maxOf { with(density) { measure.measure(it.label, labelStyle).size.width.toDp() } }
            val iconSize = 18.dp
            val iconButton = 48.dp
            val labelGap = 6.dp
            val gaps = ButtonGroupDefaults.ConnectedSpaceBetween * (modes.size - 1)
            val expandedButton = maxOf(iconButton, labelWidth + iconSize + labelGap + 18.dp)
            val fullLabels = maxWidth >= expandedButton * modes.size + gaps
            val compactMinimum = expandedButton + iconButton * (modes.size - 1) + gaps
            val groupWidth = maxOf(maxWidth, compactMinimum)
            val scrolling = compactMinimum > maxWidth
            val scroll = rememberScrollState()
            val activeIndex = modes.indexOf(effective).coerceAtLeast(0)
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            val viewport = maxWidth
            LaunchedEffect(scrolling, activeIndex, viewport, rtl) {
                if (!scrolling) return@LaunchedEffect
                val start = (iconButton + ButtonGroupDefaults.ConnectedSpaceBetween) * activeIndex
                val end = start + expandedButton
                val left = if (rtl) groupWidth - end else start
                val right = if (rtl) groupWidth - start else end
                val offset = with(density) {
                    val current = scroll.value.toDp()
                    minOf(maxOf(current, right - viewport), left).toPx().roundToInt()
                }
                scroll.animateScrollTo(offset.coerceIn(0, scroll.maxValue), motion.fastSpatialSpec())
            }
            Box(if (scrolling) Modifier.fillMaxWidth().horizontalScroll(scroll, reverseScrolling = rtl) else Modifier.fillMaxWidth()) {
                ChoiceGroup(modes, effective, choose, modifier = Modifier.width(groupWidth),
                    widthWeight = { mode ->
                        when {
                            fullLabels -> 1f
                            mode == effective -> (groupWidth - gaps - iconButton * (modes.size - 1)).value
                            else -> iconButton.value
                        }
                    }, accessibleLabel = { it.label }, selectWhenActive = selected == null,
                    contentPadding = PaddingValues(horizontal = 7.dp, vertical = 6.dp)) { mode ->
                    val icon = when (mode) {
                        RuntimeMode.Auto -> R.drawable.ic_runtime_hybrid
                        RuntimeMode.Chroot -> R.drawable.ic_runtime_chroot
                        RuntimeMode.PRoot -> R.drawable.ic_runtime_proot
                        RuntimeMode.Experimental -> R.drawable.ic_runtime_experimental
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(icon), null, Modifier.size(iconSize))
                        AnimatedVisibility(fullLabels || mode == effective,
                            enter = expandHorizontally(motion.fastSpatialSpec(), expandFrom = Alignment.Start) +
                                fadeIn(motion.fastEffectsSpec()),
                            exit = shrinkHorizontally(motion.fastSpatialSpec(), shrinkTowards = Alignment.Start) +
                                fadeOut(motion.fastEffectsSpec())) {
                            Text(mode.label, Modifier.padding(start = labelGap).clearAndSetSemantics {},
                                maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AnimatedContent(effective, Modifier.weight(1f),
                transitionSpec = { fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) },
                label = "Runtime explanation") { mode ->
                Text(mode.detail(), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (useGlobal != null) {
                if (selected == null) Text(tr(R.string.runtime_follows_global), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary)
                else TextButton(onClick = useGlobal) { Text(tr(R.string.runtime_inherit)) }
            }
        }
    }
}
