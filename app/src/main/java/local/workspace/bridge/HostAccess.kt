package local.workspace.bridge

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Process
import rikka.shizuku.Shizuku
import java.io.Closeable
import java.io.File

internal enum class BridgeKind(val label: String) {
    Microphone("麦克风"), Speakers("扬声器"), Camera("相机"), Wifi("Wi-Fi"), Bluetooth("蓝牙")
}

internal interface DeviceBridge {
    val kind: BridgeKind
    fun open(): Closeable
}

class HostService : IHostBridge.Stub() {
    override fun identity() = Process.myUid()
    override fun cpuTimes(): String = File("/proc/stat").bufferedReader().useLines { lines ->
        lines.takeWhile { it.startsWith("cpu") }.take(256).joinToString("\n", postfix = "\n")
    }
    override fun destroy() = kotlin.system.exitProcess(0)
}

internal class ShizukuAccess(context: Context, private val onStatus: (String) -> Unit) : Closeable {
    private val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, HostService::class.java.name))
        .processNameSuffix("workspace_bridge").daemon(false).version(2)
    private var bound = false
    @Volatile private var service: IHostBridge? = null
    private val permission = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == REQUEST) {
            if (result == PackageManager.PERMISSION_GRANTED) bind()
            else onStatus("Shizuku 授权被拒绝")
        }
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            this@ShizukuAccess.service = IHostBridge.Stub.asInterface(service)
            val status = runCatching { this@ShizukuAccess.service?.identity() }
            onStatus(status.fold({ "Shizuku UID $it" }, { "Shizuku 连接失败" }))
        }
        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            onStatus("Shizuku 已断开")
        }
    }

    init { Shizuku.addRequestPermissionResultListener(permission) }

    fun connect() {
        runCatching {
            when {
                !Shizuku.pingBinder() -> onStatus("Shizuku 当前未运行")
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> bind()
                else -> Shizuku.requestPermission(REQUEST)
            }
        }.onFailure { onStatus(it.localizedMessage ?: "Shizuku 连接失败") }
    }

    fun cpuTimes(): String? = runCatching { service?.cpuTimes()?.takeIf { it.startsWith("cpu ") } }.getOrNull()

    private fun bind() {
        if (!bound) {
            Shizuku.bindUserService(args, connection)
            bound = true
        }
    }

    override fun close() {
        Shizuku.removeRequestPermissionResultListener(permission)
        if (bound) runCatching { Shizuku.unbindUserService(args, connection, true) }
    }

    private companion object { const val REQUEST = 2583 }
}
