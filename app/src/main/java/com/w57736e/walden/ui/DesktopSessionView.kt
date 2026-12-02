package com.w57736e.walden.ui

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.display.DesktopInputPort
import com.w57736e.walden.display.DesktopOutput
import com.w57736e.walden.display.desktopGeometry
import com.w57736e.walden.model.Appearance
import com.w57736e.walden.model.DesktopBackAction
import com.w57736e.walden.model.DesktopOverlayMemory
import com.w57736e.walden.model.DisplayPath
import com.w57736e.walden.model.StatisticsMetric
import com.w57736e.walden.model.StatisticsPreferences
import com.w57736e.walden.model.corner
import com.w57736e.walden.model.placement
import com.w57736e.walden.runtime.DesktopSession
import com.w57736e.walden.tr

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun DesktopSessionView(
    current: DesktopSession, appearance: Appearance, running: Boolean,
    controller: WorkspaceController, onFinished: () -> Unit, onReturnHome: () -> Unit,
) {
    val close = { controller.stop(); onFinished() }
    val input = remember(current) { DesktopInputPort() }
    val options = current.settings.desktop
    val overlay = appearance.desktopOverlays
    var overlays by remember(current) { mutableStateOf(
        if (options.rememberOverlays) controller.desktopOverlays(current.containerId) else DesktopOverlayMemory()
    ) }
    fun updateOverlays(value: DesktopOverlayMemory) {
        if (value == overlays) return
        overlays = value
        if (options.rememberOverlays) controller.rememberDesktopOverlays(current.containerId, value)
    }
    val handlePlacement = overlays.handle ?: overlay.handlePlacement ?: (overlay.handleCorner ?: options.toolbarEdge.corner).placement
    val shortcutsPlacement = overlays.shortcuts ?: overlay.shortcutsPlacement ?: overlay.shortcutsCorner.placement
    val showDesktopShortcuts = overlays.shortcutsVisible == true
    val controlsOpen = options.controlsEnabled && (overlays.controlsOpen ?: options.toolbarInitiallyVisible)
    val expandControls: (Boolean) -> Unit = { open ->
        if (options.controlsEnabled) {
            if (open) input.releaseCapture?.invoke()
            updateOverlays(overlays.copy(controlsOpen = open))
        }
    }
    val visibleOutput = current.settings.display != DisplayPath.Headless
    var orientation by remember(current) { mutableStateOf(options.orientation) }
    var touch by remember(current) { mutableStateOf(current.settings.touch) }
    val readings = remember(current) { mutableStateOf<FrameSample?>(null) }
    var stats by remember(current) { mutableStateOf(options.statistics.copy(
        enabled = overlays.statisticsVisible ?: options.statistics.enabled,
        placementOverride = overlays.statistics ?: options.statistics.placementOverride,
    )) }
    val changeStats: (StatisticsPreferences) -> Unit = { next ->
        if (stats.enabled != next.enabled) readings.value = null
        updateOverlays(overlays.copy(
            statisticsVisible = if (stats.enabled != next.enabled) next.enabled else overlays.statisticsVisible,
            statistics = if (stats.placement != next.placement) next.placement else overlays.statistics,
        ))
        stats = next
    }
    var started by remember(current) { mutableStateOf(false) }
    var firstFrame by remember(current) { mutableStateOf(false) }
    var frameTimeout by remember(current) { mutableStateOf(false) }
    LaunchedEffect(started, firstFrame) {
        if (started && !firstFrame) {
            kotlinx.coroutines.delay(15000)
            frameTimeout = true
            controller.reportDesktop(false)
        }
    }
    val activity = LocalContext.current as? ComponentActivity
    val dimensions = desktopGeometry(current.settings, orientation).resolve(current.settings)
    var inPictureInPicture by remember(activity) { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    DisposableEffect(activity, current, dimensions) {
        val listener = androidx.core.util.Consumer<androidx.core.app.PictureInPictureModeChangedInfo> {
            inPictureInPicture = it.isInPictureInPictureMode
        }
        activity?.addOnPictureInPictureModeChangedListener(listener)
        val supported = activity?.packageManager?.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) == true
        if (supported && options.pictureInPicture) {
            val ratio = Rational(dimensions.first, dimensions.second)
            activity?.setPictureInPictureParams(PictureInPictureParams.Builder()
                .setAspectRatio(if (ratio.toFloat() in .42f..2.38f) ratio else Rational(16, 9))
                .setAutoEnterEnabled(true).build())
        }
        onDispose {
            activity?.removeOnPictureInPictureModeChangedListener(listener)
            if (supported && options.pictureInPicture)
                activity?.setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(false).build())
        }
    }
    if (visibleOutput && !inPictureInPicture) ImmersiveSystemBars()
    LaunchedEffect(started, running) {
        if (started && !running) onFinished()
    }
    androidx.compose.runtime.DisposableEffect(current) {
        onDispose {
            controller.stop()
            runCatching { current.close() }
        }
    }
    var lastBack by remember(current) { mutableStateOf<Long?>(null) }
    DesktopBackHandler(activity) {
        val now = SystemClock.uptimeMillis()
        if (controlsOpen) {
            expandControls(false)
            lastBack = null
        } else if (lastBack?.let { now - it <= options.doubleBackMillis } == true) {
            onReturnHome()
            close()
        } else {
            lastBack = now
            input.releaseCapture?.invoke()
            when (options.backAction) {
                DesktopBackAction.Backspace -> input.tap(14)
                DesktopBackAction.Escape -> input.tap(1)
                DesktopBackAction.Keyboard -> input.toggleIme?.invoke(false)
                DesktopBackAction.Ignore -> Unit
            }
        }
    }
    val collectStats = stats.enabled && visibleOutput && !inPictureInPicture
    Box(Modifier.fillMaxSize()) {
        DesktopOutput(current, input, { expandControls(!controlsOpen) }, orientation, touch, collectStats = collectStats,
            trackLow = StatisticsMetric.Low in stats,
            onStats = { readings.value = FrameSample.append(readings.value, it, StatisticsMetric.Graph in stats) }, onReady = {
            controller.startDesktop(current)
            started = true
        }, onFirstFrame = {
            firstFrame = true
            controller.reportDesktop(true)
        }) {
            if (started && !firstFrame && !frameTimeout) controller.reportDesktop(false)
            controller.append(it)
            if (!started) controller.message(it)
            onFinished()
        }
        if (!firstFrame && visibleOutput) {
            Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!frameTimeout) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(tr(if (frameTimeout) R.string.workspace_frame_missing else R.string.workspace_frame_wait))
                }
            }
        }
        if (!inPictureInPicture) {
            val overlayInsets = desktopOverlayInsets(options.avoidCutout)
            val safeStart = desktopOverlayStartInsets(overlayInsets)
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(overlayInsets).padding(desktopOverlayEdgeGap)) {
                if (collectStats) EdgeDock(stats.placement, { changeStats(stats.copy(placementOverride = it)) },
                    initialInsets = safeStart.takeIf { overlays.statistics == null }) { grip ->
                    FrameStatisticsOverlay(stats, readings, Modifier.then(grip), allowBlur = !controlsOpen)
                }
                if (options.toolbarEnabled && showDesktopShortcuts && visibleOutput) {
                    DesktopShortcutWindow(overlay.shortcutKeys(appearance.terminalShortcuts), shortcutsPlacement,
                        { updateOverlays(overlays.copy(shortcuts = it)) }, overlay.snapToEdge, input,
                        initialInsets = safeStart.takeIf { overlays.shortcuts == null })
                }
                if (options.controlsEnabled) {
                    DesktopControlOverlay(input, options, handlePlacement, { updateOverlays(overlays.copy(handle = it)) },
                        overlay.snapToEdge, overlay.iconRevision, controlsOpen, expandControls, visibleOutput,
                        showDesktopShortcuts, {
                            updateOverlays(overlays.copy(shortcutsVisible = !showDesktopShortcuts))
                            if (showDesktopShortcuts) input.clearModifiers()
                        }, stats, changeStats, current, orientation, { orientation = it }, touch, { touch = it }, close,
                        initialInsets = safeStart.takeIf { overlays.handle == null })
                }
            }
        }
    }
}
