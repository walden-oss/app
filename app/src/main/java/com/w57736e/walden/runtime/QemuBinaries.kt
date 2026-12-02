package com.w57736e.walden.runtime

import android.content.Context
import android.net.Uri
import android.system.Os
import com.w57736e.walden.R
import com.w57736e.walden.model.GuestArchitecture
import com.w57736e.walden.tr
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.TimeUnit

internal data class QemuState(
    val installed: Map<GuestArchitecture, String> = emptyMap(),
    val importing: Boolean = false,
    val error: String? = null,
)

internal class QemuBinaries(private val context: Context) {
    private val native = File(context.applicationInfo.nativeLibraryDir)
    private val storage = File(context.filesDir, "qemu-runtime")
    private val preferences = context.getSharedPreferences("qemu-runtime", Context.MODE_PRIVATE)

    fun executable(guest: GuestArchitecture): File? =
        guest.emulator?.let { File(storage, it).takeIf(File::isFile) }

    fun state() = QemuState(GuestArchitecture.entries.mapNotNull { guest ->
        executable(guest)?.let { preferences.getString(guest.name, null)?.let { release -> guest to release } }
    }.toMap())

    fun forSession(source: File, directory: File): File {
        val copy = File.createTempFile("qemu-session-", "", directory)
        try {
            Files.copy(source.toPath(), copy.toPath(), REPLACE_EXISTING)
            Os.chmod(copy.path, 0b101000000)
            return copy
        } catch (error: Exception) {
            copy.delete()
            throw error
        }
    }

    fun import(guest: GuestArchitecture, uri: Uri) {
        val name = requireNotNull(guest.emulator)
        val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use {
            it.readNBytes(maximumBytes + 1)
        }
        require(bytes.size <= maximumBytes && isStaticHostExecutable(bytes)) { tr(R.string.qemu_invalid_binary) }
        check(storage.isDirectory || storage.mkdir())
        val candidate = File.createTempFile("qemu-", "", storage)
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "qemu-check-").toFile()
        val output = File.createTempFile("qemu-", ".log", context.cacheDir)
        try {
            candidate.writeBytes(bytes)
            Os.chmod(candidate.path, 0b101000000)
            val loader = File(native, "libwalden_proot_loader.so")
            val proot = File(native, "libwalden_proot.so")
            val process = ProcessBuilder(proot.path, "--kill-on-exit", "--rootfs=${root.path}", "--cwd=/",
                "--bind=${candidate.path}:/qemu!", "/qemu", "-version")
                .redirectErrorStream(true).redirectOutput(output).apply {
                    environment().clear()
                    environment()["PROOT_TMP_DIR"] = context.cacheDir.path
                    environment()["PROOT_LOADER"] = loader.path
                }.start()
            try {
                require(process.waitFor(12, TimeUnit.SECONDS) && process.exitValue() == 0) {
                    tr(R.string.qemu_invalid_binary)
                }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
            val version = output.inputStream().use { it.readNBytes(1024).decodeToString() }
                .lineSequence().firstOrNull { it.startsWith("qemu-$name version ") }
                ?.substringAfter(" version ")?.take(120)
            require(!version.isNullOrBlank()) { tr(R.string.qemu_wrong_target, guest.nameOnLinux) }
            Files.move(candidate.toPath(), File(storage, name).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            check(preferences.edit().putString(guest.name, version).commit())
        } finally {
            candidate.delete()
            output.delete()
            root.delete()
        }
    }

    private fun isStaticHostExecutable(bytes: ByteArray): Boolean {
        val host = GuestArchitecture.host
        val elf64 = host.bits == 2
        val headerSize = if (elf64) 64 else 52
        val entrySize = if (elf64) 56 else 32
        if (bytes.size < headerSize || GuestArchitecture.identify(bytes) != host) return false
        val elf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (elf.getShort(16).toInt() !in 2..3) return false
        val offset = if (elf64) elf.getLong(32) else elf.getInt(28).toLong() and 0xffffffffL
        val size = elf.getShort(if (elf64) 54 else 42).toInt() and 0xffff
        val count = elf.getShort(if (elf64) 56 else 44).toInt() and 0xffff
        if (size < entrySize || count == 0 ||
            offset !in headerSize.toLong()..(bytes.size.toLong() - size.toLong() * count)) return false
        return (0 until count).none { elf.getInt(offset.toInt() + it * size) == 3 }
    }

    private companion object {
        const val maximumBytes = 32 * 1024 * 1024
    }
}
