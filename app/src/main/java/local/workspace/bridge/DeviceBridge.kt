package local.workspace.bridge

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
import local.workspace.model.DevicePreferences
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal class DeviceBridge(
    context: Context, val directory: File, private val preferences: DevicePreferences,
    private val guestUid: Int, private val foreground: () -> Boolean, private val speakerEnabled: () -> Boolean,
) : AutoCloseable {
    private val state = AndroidDeviceState(context)
    private val audio = AndroidAudio(context)
    private val camera by lazy { AndroidCamera(context) }
    private val clipboard by lazy { AndroidClipboard(context) }
    private val usb by lazy { context.getSystemService(UsbManager::class.java) }
    private val bound = LocalSocket(LocalSocket.SOCKET_STREAM)
    private val clients = ConcurrentHashMap.newKeySet<LocalSocket>()
    private val workers = ThreadPoolExecutor(0, 5, 10, TimeUnit.SECONDS, SynchronousQueue())
    private val sampler = Executors.newSingleThreadScheduledExecutor()
    private val busy = setOf("speaker", "microphone", "camera").associateWith { AtomicBoolean() }
    private val closed = AtomicBoolean()
    private val server: LocalServerSocket

    init {
        check(directory.mkdir())
        Os.chmod(directory.path, 493)
        val assets = buildList {
            add("bridge/workspace-device.py")
            if (preferences.status && preferences.noctalia) {
                add("bridge/workspace-network.py")
                add("dbus-fast.zip")
                add("bridge/noctalia/android-status/plugin.toml")
                add("bridge/noctalia/android-status/network.luau")
                add("bridge/noctalia/android-status/status.luau")
            }
        }
        for (asset in assets) {
            val file = File(directory, asset.removePrefix("bridge/"))
            var parent = checkNotNull(file.parentFile)
            parent.mkdirs()
            while (parent != directory) {
                Os.chmod(parent.path, 493)
                parent = checkNotNull(parent.parentFile)
            }
            context.assets.open(asset).use { input -> file.outputStream().use { input.copyTo(it) } }
            Os.chmod(file.path, 420)
        }
        val endpoint = File(directory, "device")
        server = try {
            bound.bind(LocalSocketAddress(endpoint.path, LocalSocketAddress.Namespace.FILESYSTEM))
            Os.chmod(endpoint.path, 438)
            LocalServerSocket(bound.fileDescriptor)
        } catch (error: Exception) {
            bound.close()
            throw error
        }
        if (preferences.status) {
            // Use an atomic replacement inside the mounted directory to keep a coherent snapshot.
            publish()
            sampler.scheduleWithFixedDelay(::publish, 2, 2, TimeUnit.SECONDS)
        }
        thread(name = "workspace-devices", isDaemon = true) {
            while (!closed.get()) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                clients.add(client)
                if (closed.get() || runCatching { workers.execute { serve(client) } }.isFailure) disconnect(client)
            }
        }
    }

    private fun snapshot() = state.snapshot().put("bridge", preferences.encode().put("speaker", speakerEnabled()))

    private fun publish() {
        if (closed.get()) return
        runCatching {
            val pending = Files.createTempFile(directory.toPath(), ".status-", ".json")
            try {
                Files.writeString(pending, snapshot().toString())
                Os.chmod(pending.toString(), 420)
                Files.move(pending, directory.toPath().resolve("status.json"), ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(pending)
            }
        }.onFailure { if (!closed.get()) Log.w("WorkspaceDevices", "Status snapshot failed", it) }
    }

    private fun serve(client: LocalSocket) {
        var accepted = false
        try {
            if (client.peerCredentials.uid !in setOf(guestUid, Process.myUid())) return
            client.soTimeout = 1500
            val input = client.inputStream
            val output = client.outputStream
            val command = line(input)
            if (command == "status") {
                require(preferences.status) { "Host status is disabled" }
                output.write(("OK\n" + snapshot().toString() + "\n").toByteArray())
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
        "speaker" -> speakerEnabled()
        "microphone" -> preferences.microphone && state.has(Manifest.permission.RECORD_AUDIO)
        "camera" -> preferences.camera && state.has(Manifest.permission.CAMERA)
        else -> false
    }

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
        runCatching { Os.shutdown(bound.fileDescriptor, OsConstants.SHUT_RDWR) }
        runCatching { server.close() }
        runCatching { bound.close() }
        clients.forEach(::disconnect)
        sampler.shutdownNow()
        workers.shutdownNow()
    }

    private companion object {
        val mediaRequests = setOf("speaker", "microphone", "camera front jpeg", "camera back jpeg",
            "camera front mjpeg", "camera back mjpeg")
    }
}
