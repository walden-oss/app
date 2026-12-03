package com.w57736e.walden.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Binder
import android.widget.Toast
import com.w57736e.walden.MainActivity
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceApplication
import java.util.UUID

internal data class WindowRequest(val session: String, val container: String, val action: String, val desktop: String,
                                  val withMangoHud: Boolean = false) {
    fun intent(context: Context, window: Int = 0) = Intent(context, WaylandWindowActivity::class.java)
        .setAction(Intent.ACTION_VIEW)
        .setData(Uri.Builder().scheme("walden-window").authority(session).appendPath(window.toString()).build())
        .putExtra("container", container).putExtra("action", action).putExtra("desktop", desktop).putExtra("mangoHud", withMangoHud)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)

    companion object {
        fun create(container: String, action: String, desktop: String, withMangoHud: Boolean = false) =
            WindowRequest(UUID.randomUUID().toString(), container, action, desktop, withMangoHud)
        fun from(intent: Intent): WindowRequest? {
            return WindowRequest(intent.data?.host ?: return null,
            intent.getStringExtra("container") ?: return null, intent.getStringExtra("action") ?: return null,
            intent.getStringExtra("desktop") ?: return null, intent.getBooleanExtra("mangoHud", false))
        }
    }
}

class WaylandWindowService : Service() {
    internal inner class Connection : Binder() { val service get() = this@WaylandWindowService }
    private val binder = Connection()
    private val sessions = mutableMapOf<String, AppWindowSession>()
    private val workspace get() = (application as WorkspaceApplication).workspace
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private val channel = "wayland-windows"

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(NotificationChannel(channel, getString(R.string.launcher_kind),
            NotificationManager.IMPORTANCE_LOW))
    }
    override fun onBind(intent: Intent) = binder as android.os.IBinder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (intent?.action == "stop") {
            sessions.values.toList().forEach(AppWindowSession::stop)
            if (sessions.isEmpty()) stopSelf()
        }
        return START_NOT_STICKY
    }

    internal fun open(request: WindowRequest, window: Int, content: android.util.Size): AppWindowSession? {
        sessions[request.session]?.let { return it }
        if (window != 0) {
            if (sessions.isEmpty()) stopSelf()
            return null
        }
        try {
            workspace.reserveApp(request.container)
        } catch (error: IllegalStateException) {
            Toast.makeText(this, error.localizedMessage, Toast.LENGTH_LONG).show()
            if (sessions.isEmpty()) stopSelf()
            return null
        }
        val session = AppWindowSession(request, workspace, content, newWindow = { id ->
            val task = request.intent(this, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val visible = sessions[request.session]?.foreground == true
            if (visible) startActivity(task) else notifications.notify(1, notification(task))
            visible
        }, finished = { failure ->
            sessions.remove(request.session)
            workspace.releaseApp(request.container)
            failure?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
            if (sessions.isEmpty()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } else notifications.notify(1, notification())
        })
        sessions[request.session] = session
        session.start()
        return session
    }

    private fun notification(window: Intent? = null): Notification {
        val intent = window ?: Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return Notification.Builder(this, channel).setSmallIcon(R.drawable.workspace_mark_monochrome)
            .setContentTitle(getString(R.string.launcher_notification)).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, intent, flags))
            .addAction(Notification.Action.Builder(null, getString(R.string.text_stop_session),
                PendingIntent.getService(this, 0, Intent(this, javaClass).setAction("stop"), flags)).build())
            .build()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (sessions.isEmpty()) stopSelf()
        return false
    }

    override fun onDestroy() {
        sessions.values.toList().forEach(AppWindowSession::stop)
        super.onDestroy()
    }
}
