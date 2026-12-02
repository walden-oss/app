package com.w57736e.walden.bridge

import android.Manifest
import android.content.Context
import android.hardware.usb.UsbManager
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.w57736e.walden.model.DevicePreferences
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

internal data class DesktopMedia(val speaker: Boolean, val microphone: Boolean, val camera: Boolean) {
    val enabled get() = speaker || microphone || camera
}

internal class DeviceBridge(
    private val context: Context, val directory: File, private val preferences: DevicePreferences,
    private val guestUid: Int, private val foreground: () -> Boolean,
) : AutoCloseable {
    private val audio = AndroidAudio(context)
    private val camera by lazy { AndroidCamera(context) }
    private val clipboard by lazy { AndroidClipboard(context) }
    private val usb by lazy { context.getSystemService(UsbManager::class.java) }
    private val bound = LocalSocket(LocalSocket.SOCKET_STREAM)
    private val clients = ConcurrentHashMap.newKeySet<LocalSocket>()
    private val workers = ThreadPoolExecutor(0, 5, 10, TimeUnit.SECONDS, SynchronousQueue())
    private val busy = setOf("speaker", "microphone", "camera").associateWith { AtomicBoolean() }
    private val closed = AtomicBoolean()
    private val mediaLock = ReentrantLock()
    private val mediaChanged = mediaLock.newCondition()
    private var mediaWaiter: LocalSocket? = null
    @Volatile private var media = DesktopMedia(false, false, false)
    private val server: LocalServerSocket

    init {
        check(directory.mkdir())
        Os.chmod(directory.path, 493)
        val helper = File(directory, "workspace-device.py")
        context.assets.open("bridge/workspace-device.py").use { input -> helper.outputStream().use { input.copyTo(it) } }
        Os.chmod(helper.path, 420)
        val endpoint = File(directory, "device")
        server = try {
            bound.bind(LocalSocketAddress(endpoint.path, LocalSocketAddress.Namespace.FILESYSTEM))
            Os.chmod(endpoint.path, 438)
            LocalServerSocket(bound.fileDescriptor)
        } catch (error: Exception) {
            bound.close()
            throw error
        }
        thread(name = "workspace-devices", isDaemon = true) {
            while (!closed.get()) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                clients.add(client)
                if (closed.get() || runCatching { workers.execute { serve(client) } }.isFailure) disconnect(client)
            }
        }
    }

    fun updateMedia(value: DesktopMedia): Unit = mediaLock.withLock {
        media = value
        if (value.enabled) mediaChanged.signalAll()
    }

    private fun serve(client: LocalSocket) {
        var accepted = false
        try {
            if (client.peerCredentials.uid !in setOf(guestUid, Process.myUid())) return
            client.soTimeout = 1500
            val input = client.inputStream
            val output = client.outputStream
            val command = line(input)
            if (command == "wait-media" || command == "wait-microphone") {
                fun ready() = if (command == "wait-media") media.enabled
                    else media.microphone && has(Manifest.permission.RECORD_AUDIO)
                mediaLock.withLock {
                    // A guest retry can replace a watcher that was blocked before the old guest exited.
                    mediaWaiter = client
                    mediaChanged.signalAll()
                    try {
                        while (mediaWaiter === client && !ready() && !closed.get()) mediaChanged.await()
                        check(!closed.get()) { "Device bridge closed" }
                        check(mediaWaiter === client) { "Media watcher replaced" }
                    } finally {
                        if (mediaWaiter === client) mediaWaiter = null
                    }
                }
                output.write("OK\n".toByteArray())
                return
            }
            if (command.startsWith("clipboard ")) {
                check(preferences.clipboard && foreground()) { "Clipboard disabled or workspace is in the background" }
                val reply = if (command == "clipboard set") {
                    val data = input.readNBytes(AndroidClipboard.LIMIT + 1)
                    check(foreground()) { "Workspace is in the background" }
                    clipboard.set(data)
                    ""
                } else {
                    val revision = command.removePrefix("clipboard get ").toLongOrNull() ?: error("Invalid clipboard command")
                    clipboard.readSince(revision).toString()
                }
                output.write(("OK\n" + reply + "\n").toByteArray())
                return
            }
            if (command == "usb") {
                check((preferences.usbAuto || preferences.usbDevice.isNotEmpty()) && foreground()) {
                    "No USB device selected or workspace is in the background"
                }
                val manager = usb ?: error("USB host mode is unavailable")
                val device = manager.bridgeDevice(preferences) ?: error("No authorized USB device is connected")
                check(manager.hasPermission(device)) { "Android USB permission has not been granted" }
                val connection = checkNotNull(manager.openDevice(device)) { "Android could not open the USB device" }
                try {
                    ParcelFileDescriptor.fromFd(connection.fileDescriptor).use { fd ->
                        // Android's USB connection may have already read the descriptors.
                        try {
                            Os.lseek(fd.fileDescriptor, 0, OsConstants.SEEK_SET)
                        } catch (error: ErrnoException) {
                            if (error.errno != OsConstants.ESPIPE) throw error
                        }
                        client.setFileDescriptorsForSend(arrayOf(fd.fileDescriptor))
                        output.write("OK\n".toByteArray())
                    }
                } finally {
                    connection.close()
                }
                return
            }
            val kind = command.substringBefore(' ')
            require(command in mediaRequests) { "Unknown device request" }
            val lease = busy[kind] ?: error("Unknown device")
            check(allowed(kind)) { "Device disabled, no permission, or workspace is in the background" }
            check(lease.compareAndSet(false, true)) { "Device already in use" }
            try {
                output.write("OK\n".toByteArray())
                accepted = true
                client.soTimeout = 350
                val available = { allowed(kind) }
                when (kind) {
                    "speaker" -> audio.play(input, preferences.audioOutput, available)
                    "microphone" -> audio.capture(output, preferences.audioInput, available)
                    "camera" -> camera.stream(output, command.contains(" front"), command.endsWith(" jpeg"), available)
                }
            } finally {
                lease.set(false)
            }
        } catch (error: Exception) {
            if (!accepted) runCatching { client.outputStream.write("ERR ${error.message.orEmpty().lineSequence().first()}\n".toByteArray()) }
            else if (!closed.get()) Log.d("WorkspaceDevices", "Device stream ended: ${error.message}")
        } finally {
            disconnect(client)
        }
    }

    private fun allowed(kind: String): Boolean = !closed.get() && foreground() && when (kind) {
        "speaker" -> media.speaker
        "microphone" -> media.microphone && has(Manifest.permission.RECORD_AUDIO)
        "camera" -> media.camera && has(Manifest.permission.CAMERA)
        else -> false
    }

    private fun has(permission: String) =
        context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun line(input: InputStream): String {
        val result = StringBuilder()
        repeat(64) {
            val data = input.read()
            if (data == 10) return result.toString()
            require(data in 32..126) { "Invalid device command" }
            result.append(data.toChar())
        }
        error("Device command too long")
    }

    private fun disconnect(client: LocalSocket) {
        clients.remove(client)
        runCatching { client.close() }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        mediaLock.withLock { mediaChanged.signalAll() }
        runCatching { Os.shutdown(bound.fileDescriptor, OsConstants.SHUT_RDWR) }
        runCatching { server.close() }
        runCatching { bound.close() }
        clients.forEach(::disconnect)
        workers.shutdownNow()
    }

    private companion object {
        val mediaRequests = setOf("speaker", "microphone", "camera front jpeg", "camera back jpeg",
            "camera front mjpeg", "camera back mjpeg")
    }
}
