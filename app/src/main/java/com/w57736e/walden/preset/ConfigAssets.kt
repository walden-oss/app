package com.w57736e.walden.preset

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

internal class ConfigAssets(private val directory: File) {
    fun store(config: PreparedConfig): GuestConfiguration {
        Files.createDirectories(directory.toPath())
        val digests = config.assets.mapValues { (_, content) ->
            val digest = content.configHash()
            val target = path(digest)
            if (!Files.exists(target)) {
                val staging = Files.createTempFile(directory.toPath(), ".asset-", ".tmp")
                try {
                    Files.write(staging, content)
                    Files.move(staging, target, ATOMIC_MOVE)
                } finally {
                    Files.deleteIfExists(staging)
                }
            }
            read(digest)
            digest
        }
        return config.manifest.configuration.copy(assetDigests = digests)
    }

    fun read(digest: String): ByteArray =
        Files.newInputStream(path(digest)).use { it.readConfigBytes(ConfigAssetLimit) }.verifyConfigDigest(digest)

    private fun path(digest: String) = directory.toPath().resolve(digest.also { require(configDigest.matches(it)) })
}
