package com.w57736e.walden.bridge

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.msgpack.core.MessagePack
import org.msgpack.core.MessagePacker
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** A private, read-only status producer for one guest bus. The receiver owns its D-Bus objects. */
internal class SystemBusBridge(
    context: Context, private val guestUid: Int, readPrivileged: (Boolean, Boolean) -> JSONObject,
) : AutoCloseable {
    val directory: File = Files.createTempDirectory(context.cacheDir.toPath(), "ws-system-").toFile()
    val runtime = File(directory, "run")
    private val closed = AtomicBoolean()
    private val endpoint = LocalSocket(LocalSocket.SOCKET_SEQPACKET)
    @Volatile var rootAvailable = false
    private val state = AndroidDeviceState(context) { wifi, bluetooth ->
        val result = readPrivileged(wifi, bluetooth)
        val rootWifi = wifi && !result.has("wifi")
        val rootBt = bluetooth && !result.has("bluetoothState")
        if (rootAvailable && (rootWifi || rootBt)) {
            val root = RadioDiagnostics.snapshot(rootWifi, rootBt, root = true)
            root.keys().forEach { result.put(it, root.get(it)) }
        }
        result
    }
    private val server: LocalServerSocket

    init {
        try {
            Os.chmod(directory.path, 493)
            check(runtime.mkdir())
            Os.chmod(runtime.path, 448)
            for (asset in listOf("bridge/start-system-bus.sh", "bridge/system-bus.conf", "bridge/workspace-system.py",
                "bridge/workspace_state.py", "dbus-fast.zip", "msgpack.zip")) {
                val target = File(directory, asset.substringAfterLast('/'))
                context.assets.open(asset).use { input -> target.outputStream().use { input.copyTo(it) } }
                Os.chmod(target.path, 420)
            }
            val socket = File(directory, "state")
            endpoint.bind(LocalSocketAddress(socket.path, LocalSocketAddress.Namespace.FILESYSTEM))
            Os.chmod(socket.path, 438)
            server = LocalServerSocket(endpoint.fileDescriptor)
        } catch (error: Exception) {
            endpoint.close()
            state.close()
            directory.deleteRecursively()
            throw error
        }
        thread(name = "workspace-system-state", isDaemon = true) {
            while (!closed.get()) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                client.use {
                    runCatching {
                        if (it.peerCredentials.uid == guestUid || it.peerCredentials.uid == Process.myUid()) {
                            val packet = MessagePack.newDefaultBufferPacker().use { packer ->
                                packer.packJson(state.snapshot())
                                packer.toByteArray()
                            }
                            check(packet.size in 1..65536)
                            // A single write is one SOCK_SEQPACKET record.
                            it.outputStream.write(packet)
                        }
                    }.onFailure { if (!closed.get()) Log.d("WorkspaceSystem", "Status request ended: ${it.message}") }
                }
            }
        }
    }

    fun wrap(command: List<String>) = listOf("/bin/sh", "$guestDirectory/start-system-bus.sh") + command

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { Os.shutdown(endpoint.fileDescriptor, OsConstants.SHUT_RDWR) }
        runCatching { server.close() }
        runCatching { endpoint.close() }
        state.close()
        directory.deleteRecursively()
    }

    private fun MessagePacker.packJson(value: Any?) {
        when (value) {
            is JSONObject -> {
                packMapHeader(value.length())
                for (key in value.keys()) {
                    packString(key)
                    packJson(value.get(key))
                }
            }
            is JSONArray -> {
                packArrayHeader(value.length())
                for (i in 0 until value.length()) packJson(value.get(i))
            }
            is Boolean -> packBoolean(value)
            is Int -> packInt(value)
            is Long -> packLong(value)
            is Number -> packDouble(value.toDouble())
            is String -> packString(value)
            else -> packNil()
        }
    }

    companion object {
        const val guestDirectory = "/tmp/workspace-system"
    }
}
