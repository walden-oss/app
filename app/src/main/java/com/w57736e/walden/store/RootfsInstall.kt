package com.w57736e.walden.store

import com.w57736e.walden.model.RuntimeMode
import com.w57736e.walden.model.validGuestUsername
import com.w57736e.walden.preset.GuestConfiguration
import com.w57736e.walden.preset.GuestPreset
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.UUID

internal data class RootfsImage(val digest: String, val size: Long?, val remote: RootfsRelease? = null) {
    init {
        require(digest.matches(Regex("[a-f0-9]{64}")) && (size == null || size > 0))
        require(remote == null || remote.digest == digest)
    }

    fun encode() = JSONObject().put("digest", digest).put("size", size).put("remote", remote?.encode())

    companion object {
        fun from(release: RootfsRelease) = RootfsImage(release.digest, release.size, release)
        fun decode(json: JSONObject) = RootfsImage(json.getString("digest"),
            json.optLong("size").takeIf { it > 0 }, json.optJSONObject("remote")?.let(RootfsRelease::decode))
    }
}

internal data class RootfsInstall(
    val name: String,
    val image: RootfsImage,
    val configuration: GuestConfiguration = GuestConfiguration(),
    val runtimePin: RuntimeMode? = null,
    val targetId: String? = null,
    val retiredStorageId: String? = null,
    val expectedDistro: String? = image.remote?.distroId,
    val generation: String = UUID.randomUUID().toString(),
    val guestUsername: String? = null,
    val installRuntimePackages: Boolean = false,
    val importedImage: Boolean = false,
) {
    init { require(guestUsername.isNullOrEmpty() || validGuestUsername(guestUsername)) }

    val logicalId get() = targetId ?: generation

    fun encode() = JSONObject().put("schema", 1).put("generation", generation).put("name", name)
        .put("image", image.encode()).put("configuration", configuration.encode()).put("runtime", runtimePin?.name)
        .put("targetId", targetId)
        .put("retiredStorageId", retiredStorageId).put("expectedDistro", expectedDistro).put("guestUsername", guestUsername)
        .put("installRuntimePackages", installRuntimePackages).put("importedImage", importedImage)

    companion object {
        fun decode(json: JSONObject): RootfsInstall {
            require(json.getInt("schema") == 1)
            val name = json.getString("name")
            val configuration = json.optJSONObject("configuration")?.let { GuestConfiguration.decode(it, name) }
                ?: json.optJSONObject("preset")?.let(GuestPreset::decode)?.configuration ?: GuestConfiguration()
            return RootfsInstall(name, RootfsImage.decode(json.getJSONObject("image")), configuration,
                json.optString("runtime").takeIf(String::isNotEmpty)?.let(RuntimeMode::valueOf), json.optString("targetId").ifEmpty { null },
                json.optString("retiredStorageId").ifEmpty { null }, json.optString("expectedDistro").ifEmpty { null },
                json.getString("generation"), json.optString("guestUsername").takeUnless { json.isNull("guestUsername") }, json.optBoolean("installRuntimePackages"),
                json.optBoolean("importedImage", configuration.recipe == null && json.getJSONObject("image").isNull("remote")))
        }
    }
}

internal data class InstallStep(val number: Int, val total: Int, val label: String, val showsGuestLog: Boolean) {
    fun encode() = JSONObject().put("number", number).put("total", total).put("label", label)
        .put("showsGuestLog", showsGuestLog)

    companion object {
        fun decode(json: JSONObject): InstallStep {
            val number = json.getInt("number")
            val total = json.getInt("total")
            return InstallStep(number, total, json.getString("label"), json.optBoolean("showsGuestLog", total > 4 && number >= 4))
        }
    }
}

internal data class InstallCheckpoint(
    val plan: RootfsInstall, val step: InstallStep? = null, val failed: Boolean = false, val error: String? = null,
) {
    fun encode() = plan.encode().put("step", step?.encode()).put("failed", failed).put("error", error)

    companion object {
        fun decode(json: JSONObject) = InstallCheckpoint(RootfsInstall.decode(json),
            json.optJSONObject("step")?.let(InstallStep::decode), json.optBoolean("failed"),
            json.optString("error").takeIf(String::isNotBlank))
    }
}

internal class RootfsImages(files: File) {
    val directory = File(files, "rootfs-images").apply { mkdirs() }
    fun archive(image: RootfsImage) = File(directory, "${image.digest}.tar")
    fun partial(image: RootfsImage) = File(directory, "${image.digest}.part")

    fun capture(input: InputStream): RootfsImage {
        val stage = File.createTempFile("local-", ".part", directory)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            stage.outputStream().buffered().use { output ->
                val bytes = ByteArray(65536)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val count = input.read(bytes)
                    if (count < 0) break
                    size += count
                    digest.update(bytes, 0, count)
                    output.write(bytes, 0, count)
                }
            }
            val image = RootfsImage(digest.digest().hex(), size)
            Files.move(stage.toPath(), archive(image).toPath(), ATOMIC_MOVE)
            return image
        } finally {
            stage.delete()
        }
    }
}

internal class InstallTranscript(private val file: File) {
    @Synchronized
    fun reset() { file.delete() }

    @Synchronized
    fun read(): ByteArray = if (file.isFile) file.readBytes() else byteArrayOf()

    @Synchronized
    fun append(bytes: ByteArray, length: Int) {
        RandomAccessFile(file, "rw").use { log ->
            if (log.length() > 512 * 1024) {
                val saved = ByteArray(192 * 1024)
                log.seek(log.length() - saved.size)
                log.readFully(saved)
                log.setLength(0)
                log.write(saved)
            }
            log.seek(log.length())
            log.write(bytes, 0, length)
        }
    }
}

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
