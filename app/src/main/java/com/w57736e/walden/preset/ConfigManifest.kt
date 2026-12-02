package com.w57736e.walden.preset

import org.json.JSONObject
import java.io.InputStream
import java.security.MessageDigest
import com.w57736e.walden.store.hex

internal const val ConfigAssetLimit = 256 * 1024
internal const val ConfigManifestLimit = 512 * 1024
internal val configDigest = Regex("[a-f0-9]{64}")
private val pathSegment = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")

internal fun validConfigPath(path: String) =
    path.length in 1..512 && path.split('/').all(pathSegment::matches)

internal fun InputStream.readConfigBytes(limit: Int): ByteArray =
    readNBytes(limit + 1).also { require(it.size <= limit) { "Configuration file exceeds the size limit" } }

internal fun ByteArray.configHash() = MessageDigest.getInstance("SHA-256").digest(this).hex()

internal fun ByteArray.verifyConfigDigest(expected: String) = also {
    require(configDigest.matches(expected) && configHash() == expected) { "Configuration download checksum mismatch" }
}

internal data class ConfigManifest(
    val id: String,
    val name: String,
    val version: String,
    val summary: String,
    val configuration: GuestConfiguration,
) {
    val assetNames: Set<String> get() = configuration.recipe?.files.orEmpty().mapNotNull(GuestFile::asset).toSet()

    companion object {
        fun decode(bytes: ByteArray): ConfigManifest {
            val json = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
            require(json.getInt("schema") == 2) { "Unsupported container configuration schema" }
            val id = json.getString("id")
            val name = json.getString("name")
            val version = json.getString("version")
            val summary = json.optString("summary")
            require(presetId.matches(id) && name.isNotBlank() && name.length <= 80 && name.none(Char::isISOControl))
            require(version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][A-Za-z0-9.-]+)?")) && version.length <= 32)
            require(summary.length <= 280 && summary.none(Char::isISOControl))
            val launch = GuestLaunch.decode(json.getJSONObject("launch"))
            val recipe = json.optJSONObject("install")?.let { GuestRecipe.decode(it, name, relativeAssets = true) }
            val paths = recipe?.files.orEmpty().map(GuestFile::path)
            require(paths.distinct().size == paths.size) { "Duplicate configuration file destination" }
            return ConfigManifest(id, name, version, summary, GuestConfiguration(launch, recipe))
        }
    }
}

internal data class PreparedConfig(val manifest: ConfigManifest, val assets: Map<String, ByteArray>) {
    init {
        require(assets.keys == manifest.assetNames && assets.values.all { it.size <= ConfigAssetLimit }) {
            "Configuration resources do not match the manifest"
        }
    }
}
