package com.w57736e.walden.bridge

import com.w57736e.walden.R
import com.w57736e.walden.tr

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Process
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.Closeable
import java.io.File

class HostService : IHostBridge.Stub() {
    override fun identity() = Process.myUid()
    override fun procSnapshot() = JSONObject(readProcFiles()).toString()
    override fun radioSnapshot(wifi: Boolean, bluetooth: Boolean) =
        RadioDiagnostics.snapshot(wifi, bluetooth).toString()
    override fun destroy() = kotlin.system.exitProcess(0)
}

internal class ShizukuAccess(context: Context, private val statusChanged: (String, Boolean) -> Unit) : Closeable {
    private fun onStatus(message: String, authorized: Boolean = false) = statusChanged(message, authorized)
    private val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, HostService::class.java.name))
        .processNameSuffix("workspace_bridge").daemon(false).version(5)
    private var bound = false
    @Volatile private var service: IHostBridge? = null
    private val permission = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == REQUEST) {
            if (result == PackageManager.PERMISSION_GRANTED) bind()
            else onStatus(tr(R.string.text_shizuku_authorization_denied))
        }
    }
    private val binderReady = Shizuku.OnBinderReceivedListener {
        runCatching {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) bind()
            else onStatus(tr(R.string.text_shizuku_is_running_authorization_available))
        }.onFailure { onStatus(tr(R.string.text_shizuku_connection_failed)) }
    }
    private val binderDead = Shizuku.OnBinderDeadListener { disconnected() }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            this@ShizukuAccess.service = IHostBridge.Stub.asInterface(service)
            val uid = runCatching { this@ShizukuAccess.service?.identity() }.getOrNull()
            if (uid == null) onStatus(tr(R.string.text_shizuku_connection_failed))
            else onStatus(tr(R.string.workspace_shizuku_authorized, uid), authorized = true)
        }
        override fun onServiceDisconnected(name: ComponentName) {
            disconnected()
        }
    }

    init {
        Shizuku.addRequestPermissionResultListener(permission)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addBinderReceivedListenerSticky(binderReady)
    }

    fun connect() {
        runCatching {
            when {
                !Shizuku.pingBinder() -> onStatus(tr(R.string.text_shizuku_is_stopped))
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> bind()
                else -> Shizuku.requestPermission(REQUEST)
            }
        }.onFailure { onStatus(it.localizedMessage ?: tr(R.string.text_shizuku_connection_failed)) }
    }

    fun procSnapshot(): Map<String, String> {
        val privileged = runCatching { service?.procSnapshot()?.let(::JSONObject) }.getOrNull()
        val fromShell = procNames.mapNotNull { name ->
            privileged?.optString(name)?.takeIf(String::isNotBlank)?.let { name to it }
        }.toMap()
        return if (fromShell.size == procNames.size) fromShell else readProcFiles() + fromShell
    }

    fun radioSnapshot(wifi: Boolean, bluetooth: Boolean): JSONObject =
        runCatching { service?.radioSnapshot(wifi, bluetooth)?.let(::JSONObject) }.getOrNull() ?: JSONObject()

    private fun disconnected() {
        bound = false
        service = null
        onStatus(tr(R.string.text_shizuku_disconnected))
    }

    private fun bind() {
        if (!bound) {
            Shizuku.bindUserService(args, connection)
            bound = true
        }
    }

    override fun close() {
        Shizuku.removeRequestPermissionResultListener(permission)
        Shizuku.removeBinderReceivedListener(binderReady)
        Shizuku.removeBinderDeadListener(binderDead)
        if (bound) runCatching { Shizuku.unbindUserService(args, connection, true) }
    }

    private companion object { const val REQUEST = 2583 }
}

internal val procNames = listOf("stat", "meminfo", "loadavg", "uptime")

private fun readProcFiles() = procNames.mapNotNull { name ->
    runCatching {
        File("/proc/$name").inputStream().use { input ->
            val bytes = input.readNBytes(262145)
            if (bytes.isEmpty() || bytes.size > 262144) null else name to bytes.toString(Charsets.UTF_8)
        }
    }.getOrNull()
}.toMap()
