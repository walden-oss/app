package com.w57736e.walden.launcher

import android.content.Context
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import com.w57736e.walden.R
import java.util.UUID

internal const val pinnedAction = "com.w57736e.walden.OPEN_LINUX_APP"

internal fun pinApp(context: Context, container: String, action: String, app: LauncherApp) {
    val id = UUID.nameUUIDFromBytes("$container\u0000$action\u0000${app.entry.id}".toByteArray()).toString()
    val request = WindowRequest(id, container, action, app.entry.id)
    val shortcut = ShortcutInfo.Builder(context, id).setShortLabel(app.entry.name)
        .setIcon(app.icon?.let(Icon::createWithBitmap) ?: Icon.createWithResource(context, R.mipmap.workspace_icon))
        .setIntent(request.intent(context).setAction(pinnedAction)).build()
    context.getSystemService(ShortcutManager::class.java).requestPinShortcut(shortcut, null)
}
