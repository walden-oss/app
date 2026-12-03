package com.w57736e.walden.ui

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*

@Composable
internal fun desktopPictureInPicture(activity: ComponentActivity?, enabled: Boolean, width: Int, height: Int): Boolean {
    var inPictureInPicture by remember(activity) { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    DisposableEffect(activity, enabled, width, height) {
        val listener = androidx.core.util.Consumer<androidx.core.app.PictureInPictureModeChangedInfo> {
            inPictureInPicture = it.isInPictureInPictureMode
        }
        activity?.addOnPictureInPictureModeChangedListener(listener)
        val supported = activity?.packageManager?.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) == true
        if (supported && enabled) {
            val ratio = Rational(width.coerceAtLeast(1), height.coerceAtLeast(1))
            activity?.setPictureInPictureParams(PictureInPictureParams.Builder()
                .setAspectRatio(if (ratio.toFloat() in .42f..2.38f) ratio else Rational(16, 9))
                .setAutoEnterEnabled(true).build())
        }
        onDispose {
            activity?.removeOnPictureInPictureModeChangedListener(listener)
            if (supported && enabled)
                activity?.setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(false).build())
        }
    }
    return inPictureInPicture
}
