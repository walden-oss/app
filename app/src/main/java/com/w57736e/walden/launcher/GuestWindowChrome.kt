package com.w57736e.walden.launcher

import android.app.Activity
import android.app.ActivityManager.TaskDescription
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.view.Window
import android.view.WindowInsetsController
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.core.graphics.ColorUtils
import com.w57736e.walden.R

@Composable
internal fun GuestWindowChrome(activity: Activity, color: Int, label: String?, icon: Bitmap?) {
    LaunchedEffect(activity, color) {
        val window = activity.window
        window.setBackgroundDrawable(ColorDrawable(color))
        window.setResizingCaptionDrawable(ColorDrawable(color))
        window.isNavigationBarContrastEnforced = false
        val darkIcons = ColorUtils.calculateContrast(Color.BLACK, color) > ColorUtils.calculateContrast(Color.WHITE, color)
        var icons = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        var caption = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            icons = icons or WindowInsetsController.APPEARANCE_LIGHT_CAPTION_BARS
            caption = WindowInsetsController.APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND
        } else {
            @Suppress("DEPRECATION")
            window.apply {
                statusBarColor = color
                navigationBarColor = color
                setDecorCaptionShade(if (darkIcons) Window.DECOR_CAPTION_SHADE_DARK else Window.DECOR_CAPTION_SHADE_LIGHT)
            }
        }
        window.insetsController?.setSystemBarsAppearance(caption or (if (darkIcons) icons else 0), caption or icons)
    }
    LaunchedEffect(activity, label, icon, color) {
        if (label == null) return@LaunchedEffect
        activity.title = label
        val task = TaskDescription.Builder().setLabel(label).setPrimaryColor(color).setBackgroundColor(color)
            .setStatusBarColor(color).setNavigationBarColor(color)
        @Suppress("DEPRECATION")
        val description = when {
            icon == null -> task.setIcon(R.drawable.ic_guest_app).build()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN -> task.setIcon(Icon.createWithBitmap(icon)).build()
            else -> TaskDescription(label, icon, color)
        }
        activity.setTaskDescription(description)
    }
}
