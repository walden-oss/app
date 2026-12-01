package local.workspace.runtime

import android.content.Context
import android.net.Uri
import android.system.Os
import android.util.AtomicFile
import local.workspace.R
import local.workspace.model.GuestArchitecture
import local.workspace.tr
import org.apache.commons.compress.archivers.ar.ArArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.tukaani.xz.XZInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

internal enum class PRootSource(val title: Int) {
    Builtin(R.string.proot_builtin),
    Official(R.string.proot_official),
    Custom(R.string.proot_custom),
}

internal data class PRootBinaryState(
    val selected: PRootSource = PRootSource.Builtin,
    val installed: Map<PRootSource, String> = emptyMap(),
    val latest: PRootRelease? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

internal data class PRootExecutable(
    val command: List<String>,
    val libraries: String? = null,
    val preload: String? = null,
)

internal class PRootBinaries(private val context: Context) {
    private val repository = TermuxPRootRepository(context)
    private val native = File(context.applicationInfo.nativeLibraryDir)
    private val host = GuestArchitecture.host
    private val storage = File(context.filesDir,
        if (host == GuestArchitecture.ARM64) "host-proot" else "host-proot-${host.nameOnLinux}")
    private val preferences = context.getSharedPreferences("host-proot", Context.MODE_PRIVATE)
    private val versionPattern = Regex("""\b\d+\.\d+\.\d+(?:[.\w+-]*)""")
    private val nativeBinary = File(native, "libworkspace_proot.so")
    private val loader = File(native, "libworkspace_proot_loader.so")
    private val dependencies = File(context.cacheDir, "proot-libs")

    private fun file(source: PRootSource) = File(storage, source.name.lowercase())
    private fun selected() = PRootSource.entries.firstOrNull {
        preferences.getString("source", null) == it.name && file(it).isFile
    } ?: PRootSource.Builtin

    fun state() = PRootBinaryState(selected(), PRootSource.entries.mapNotNull { source ->
        if (source == PRootSource.Builtin) source to bundledVersion
        else if (file(source).isFile) preferences.getString(source.name, null)?.let { source to it }
        else null
    }.toMap())

    fun select(source: PRootSource) {
        require(source == PRootSource.Builtin || file(source).isFile)
        check(preferences.edit().putString("source", source.name).commit())
    }

    fun executable(builtin: Boolean = false): PRootExecutable {
        val source = if (builtin) PRootSource.Builtin else selected()
        if (source == PRootSource.Builtin) return PRootExecutable(listOf(nativeBinary.path))
        return downloaded(file(source))
    }

    private fun downloaded(binary: File): PRootExecutable {
        check(dependencies.isDirectory || dependencies.mkdirs())
        // The Termux package asks for the upstream libtalloc SONAME.
        val talloc = File(dependencies, "libtalloc.so.2")
        synchronized(this) {
            val bundled = File(native, "libworkspace_talloc.so")
            if (runCatching { Os.readlink(talloc.path) }.getOrNull() != bundled.path) {
                talloc.delete()
                Os.symlink(bundled.path, talloc.path)
            }
        }
        val linker = if (host.bits == 2) "/system/bin/linker64" else "/system/bin/linker"
        return PRootExecutable(listOf(linker, binary.path), "${dependencies.path}:${native.path}",
            File(native, "libworkspace_proot_links.so").path)
    }

    fun latest(): PRootRelease = repository.latest()

    fun install(release: PRootRelease) {
        install(PRootSource.Official, debBinary(repository.download(release)), release.version)
    }

    fun import(uri: Uri) {
        val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.bounded(prootBinaryLimit) }
        val binary = if (bytes.take(8) == "!<arch>\n".encodeToByteArray().toList()) debBinary(bytes) else bytes
        install(PRootSource.Custom, binary)
    }

    private fun install(source: PRootSource, bytes: ByteArray, packageVersion: String? = null) {
        require(GuestArchitecture.identify(bytes) == host) {
            tr(R.string.proot_invalid_binary)
        }
        val elf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(elf.getShort(16).toInt() == 3) {
            tr(R.string.proot_invalid_binary)
        }
        check(storage.isDirectory || storage.mkdir())
        val staged = File.createTempFile("proot-", "", storage)
        try {
            staged.writeBytes(bytes)
            Os.chmod(staged.path, 0b101000000)
            val candidate = downloaded(staged)
            val output = check(candidate, "--version")
            val version = versionPattern.find(output)?.value ?: error(tr(R.string.proot_invalid_binary))
            val usage = check(candidate, "--help")
            require(listOf("--link2symlink", "--sysvipc", "--kill-on-exit", "--change-id").all(usage::contains)) {
                tr(R.string.proot_missing_features)
            }
            // The matching loader stays in the signed APK. Check its protocol
            // before making the downloaded executable available.
            val probeRoot = File(context.cacheDir, "proot-verify").apply { mkdirs() }
            val probe = File(native, "libworkspace_proot_probe.so")
            check(candidate, "--rootfs=${probeRoot.path}", "--cwd=/", "--change-id=0:0",
                "--bind=${probe.path}:/probe!", "/probe")
            val name = file(source)
            val atomic = AtomicFile(name)
            val stream = atomic.startWrite()
            try {
                stream.write(bytes)
                Os.chmod("${name.path}.new", 0b101000000)
                atomic.finishWrite(stream)
            } catch (error: Exception) {
                atomic.failWrite(stream)
                throw error
            }
            check(preferences.edit().putString(source.name, packageVersion ?: version).commit())
        } finally {
            staged.delete()
        }
    }

    private fun check(binary: PRootExecutable, vararg arguments: String): String {
        val output = File.createTempFile("proot-check-", ".log", context.cacheDir)
        try {
            val process = ProcessBuilder(binary.command + arguments)
                .redirectErrorStream(true).redirectOutput(output).apply {
                    environment().clear()
                    environment()["LD_LIBRARY_PATH"] = checkNotNull(binary.libraries)
                    environment()["PROOT_LOADER"] = loader.path
                    environment()["PROOT_TMP_DIR"] = context.cacheDir.path
                }.start()
            try {
                require(process.waitFor(12, TimeUnit.SECONDS) && process.exitValue() == 0) {
                    output.inputStream().use { it.readNBytes(4096).decodeToString() }.trim()
                        .ifEmpty { tr(R.string.proot_invalid_binary) }
                }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
            return output.inputStream().use { it.bounded(65536).decodeToString() }
        } finally {
            output.delete()
        }
    }

    private fun debBinary(bytes: ByteArray): ByteArray =
        ArArchiveInputStream(bytes.inputStream()).use { ar ->
            val payload = generateSequence { ar.nextEntry }.firstOrNull { it.name == "data.tar.xz" || it.name == "data.tar.gz" }
                ?: error(tr(R.string.proot_invalid_package))
            val stream = if (payload.name.endsWith(".xz")) XZInputStream(ar, 64 * 1024) else GZIPInputStream(ar)
            TarArchiveInputStream(stream).use { tar ->
                generateSequence { tar.nextEntry }.firstOrNull {
                    it.isFile && it.name.removePrefix("./").endsWith("/usr/bin/proot")
                } ?: error(tr(R.string.proot_invalid_package))
                tar.bounded(prootBinaryLimit)
            }
        }

    private companion object {
        const val bundledVersion = "5.1.107.102"
    }
}
