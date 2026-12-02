package com.w57736e.walden

import android.app.Application
import android.content.Context
import androidx.annotation.StringRes

class WorkspaceApplication : Application() {
    internal val workspace by lazy { WorkspaceController(this) }

    override fun onCreate() {
        super.onCreate()
        appContext = this
    }
}

private lateinit var appContext: Context

internal fun tr(@StringRes id: Int, vararg arguments: Any?): String =
    if (arguments.isEmpty()) appContext.getString(id) else appContext.getString(id, *arguments)
