package com.w57736e.walden.preset

import org.json.JSONObject
import java.net.URI
import javax.net.ssl.HttpsURLConnection

internal data class CatalogConfig(
    val id: String,
    val name: String,
    val version: String,
    val summary: String,
    val base: String,
    val revision: String,
    val manifestPath: String,
    val manifestDigest: String,
    val assets: Map<String, String>,
)

internal class ConfigCatalog(private val fetch: (String, Int) -> ByteArray = ::fetchCatalogFile) {
    fun list(): List<CatalogConfig> {
        val root = json(fetch("catalog/index.json", 64 * 1024))
        require(root.getInt("schema") == 1)
        val revision = root.getString("revision")
        require(commitHash.matches(revision))
        val presets = root.getJSONObject("indexes").getJSONObject("preset")
        val path = presets.getString("path")
        require(path == "preset/index.json")
        val index = json(fetch("catalog/$path", 1024 * 1024).verifyConfigDigest(presets.getString("sha256")))
        require(index.getInt("schema") == 1 && index.getString("revision") == revision)
        val items = index.getJSONArray("entries")
        require(items.length() <= 512)
        return List(items.length()) { position ->
            val item = items.getJSONObject(position)
            val id = item.getString("id")
            val manifest = item.getString("manifest")
            require(presetId.matches(id) && validConfigPath(manifest) && manifest == "preset/$id/config.json")
            val assets = item.getJSONObject("assets")
            require(assets.length() <= 32)
            CatalogConfig(id, indexText(item, "name", 80), indexText(item, "version", 32),
                indexText(item, "summary", 280), indexText(item, "base", 100), revision, manifest,
                item.getString("sha256").also { require(configDigest.matches(it)) },
                assets.keys().asSequence().associateWith { asset ->
                    require(asset.startsWith("assets/") && validConfigPath(asset))
                    assets.getString(asset).also { require(configDigest.matches(it)) }
                })
        }.also { entries -> require(entries.distinctBy(CatalogConfig::id).size == entries.size) }
    }

    fun prepare(entry: CatalogConfig): PreparedConfig {
        val bytes = fetch("${entry.revision}/${entry.manifestPath}", ConfigManifestLimit).verifyConfigDigest(entry.manifestDigest)
        val manifest = ConfigManifest.decode(bytes)
        require(manifest.id == entry.id && manifest.name == entry.name && manifest.version == entry.version &&
            manifest.assetNames == entry.assets.keys && manifest.configuration.recipe?.rootfs != null) {
            "Catalog index and configuration manifest differ"
        }
        val base = "${entry.revision}/${entry.manifestPath.substringBeforeLast('/')}"
        return PreparedConfig(manifest, entry.assets.mapValues { (path, digest) ->
            fetch("$base/$path", ConfigAssetLimit).verifyConfigDigest(digest)
        })
    }

    private fun indexText(json: JSONObject, key: String, limit: Int) =
        json.getString(key).also { require(it.length <= limit && it.none(Char::isISOControl)) }

    private fun json(bytes: ByteArray) = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
}

private val commitHash = Regex("[0-9a-f]{40}")

private fun fetchCatalogFile(path: String, limit: Int): ByteArray {
    require(validConfigPath(path))
    val url = URI("https://raw.githubusercontent.com/walden-oss/catalog/$path").toURL()
    val connection = (url.openConnection() as HttpsURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 15_000
        instanceFollowRedirects = false
        useCaches = false
    }
    try {
        check(connection.responseCode == 200) { "Walden catalog HTTP ${connection.responseCode}" }
        return connection.inputStream.use { it.readConfigBytes(limit) }
    } finally {
        connection.disconnect()
    }
}
