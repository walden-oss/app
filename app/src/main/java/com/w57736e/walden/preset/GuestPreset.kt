package com.w57736e.walden.preset

import com.w57736e.walden.model.GuestArchitecture
import com.w57736e.walden.store.RootfsRelease
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

internal data class GuestCommand(
    val argv: List<String>,
    val environment: Map<String, String> = emptyMap(),
    val workingDirectory: String = "/",
) {
    fun encode() = JSONObject().put("argv", JSONArray(argv)).put("environment", JSONObject(environment))
        .put("workingDirectory", workingDirectory)

    companion object {
        fun decode(json: JSONObject): GuestCommand {
            val argv = json.getJSONArray("argv").strings(64)
            val directory = json.optString("workingDirectory", "/")
            require(argv.isNotEmpty() && guestPath(argv.first()) && guestPath(directory)) {
                "Preset commands and working directories must use absolute guest paths"
            }
            val environment = json.optJSONObject("environment")?.let { values ->
                values.keys().asSequence().associateWith { values.getString(it) }
            }.orEmpty()
            require(environment.size <= 64 && environment.all { (key, value) ->
                key.matches(Regex("[A-Za-z_][A-Za-z_0-9]*")) && value.length <= 4096 && '\u0000' !in value
            }) { "Invalid preset environment" }
            return GuestCommand(argv, environment, directory)
        }
    }
}

internal data class GuestFile(val path: String, val text: String?, val asset: String?, val replace: Boolean = false) {
    fun encode() = JSONObject().put("path", path).put("text", text).put("asset", asset).put("replace", replace)

    companion object {
        fun decode(json: JSONObject, relativeAssets: Boolean = false): GuestFile {
            val path = json.getString("path")
            val text = if (json.has("text")) json.getString("text") else null
            val asset = if (json.has("asset")) json.getString("asset") else null
            require(guestPath(path) && path != "/" && !path.endsWith('/') && (text == null) != (asset == null))
            require((text?.toByteArray()?.size ?: 0) <= 256 * 1024)
            require(asset == null || validConfigPath(asset) &&
                asset.startsWith(if (relativeAssets) "assets/" else "presets/files/"))
            return GuestFile(path, text, asset, json.optBoolean("replace"))
        }
    }
}

internal enum class GuestActionKind(val id: String) { Terminal("terminal"), Wayland("wayland"), Launcher("launcher") }

internal data class GuestAction(val id: String, val label: String, val kind: GuestActionKind,
    val command: GuestCommand?, val sessionBus: Boolean = true, val requiredFiles: List<String> = emptyList()) {
    fun encode() = (command?.encode() ?: JSONObject()).put("id", id).put("label", label).put("kind", kind.id)
        .put("dbusSession", sessionBus).put("requiresFiles", JSONArray(requiredFiles))

    companion object {
        fun decode(json: JSONObject): GuestAction {
            val id = json.getString("id")
            val label = json.getString("label")
            require(presetId.matches(id) && label.length in 1..80 && label.isNotBlank() && label.none(Char::isISOControl))
            val kind = GuestActionKind.entries.firstOrNull { it.id == json.getString("kind") }
                ?: error("Unknown guest action type")
            val required = json.optJSONArray("requiresFiles")?.strings(32).orEmpty()
            require(required.all(::guestPath))
            val command = if (kind == GuestActionKind.Launcher) {
                require(listOf("argv", "workingDirectory", "environment").none(json::has) && required.isEmpty())
                null
            } else GuestCommand.decode(json)
            return GuestAction(id, label, kind, command, json.optBoolean("dbusSession", true), required)
        }
    }
}

internal data class GuestLaunch(
    val actions: List<GuestAction> = emptyList(),
    val primaryId: String? = null,
    val showUserShell: Boolean = true,
    val showAdminShell: Boolean = true,
) {
    val orderedActions get() = actions.sortedBy { it.id != primaryId }

    fun encode() = JSONObject().put("actions", JSONArray(actions.map(GuestAction::encode)))
        .put("primaryId", primaryId).put("showUserShell", showUserShell).put("showAdminShell", showAdminShell)

    companion object {
        fun decode(json: JSONObject, legacy: Boolean = false): GuestLaunch {
            val actions = json.optJSONArray("actions").objects(65, GuestAction::decode)
            val primary = if (legacy) json.optJSONObject("primaryAction")?.let(GuestAction::decode) else null
            val list = listOfNotNull(primary) + actions
            val primaryId = if (legacy) primary?.id ?: actions.firstOrNull()?.id?.takeUnless { json.has("primaryAction") }
                else json.optString("primaryId").ifEmpty { null }
            val ids = list.map(GuestAction::id)
            require(ids.distinct().size == list.size && (primaryId == null || primaryId in ids)) { "Invalid action IDs" }
            return GuestLaunch(list, primaryId, json.optBoolean("showUserShell", true), json.optBoolean("showAdminShell", true))
        }
    }
}

internal data class GuestRecipe(
    val rootfs: RootfsRelease? = null,
    val packages: List<String> = emptyList(),
    val packageInstall: GuestCommand? = null,
    val prepare: List<GuestCommand> = emptyList(),
    val files: List<GuestFile> = emptyList(),
    val setup: List<GuestCommand> = emptyList(),
    val verify: List<GuestCommand> = emptyList(),
    val cleanup: List<GuestCommand> = emptyList(),
) {
    val packageCommand get() = packageInstall?.let { it.copy(argv = it.argv + packages) }
    val steps get() = prepare.size + files.size + setup.size + verify.size + cleanup.size + if (packageInstall == null) 0 else 1

    fun encode() = JSONObject().put("rootfs", rootfs?.let(::encodeRecipeRootfs)).put("packages", JSONArray(packages))
        .put("packageInstall", packageInstall?.encode()).put("files", JSONArray(files.map(GuestFile::encode)))
        .put("prepare", prepare.encoded()).put("setup", setup.encoded()).put("verify", verify.encoded())
        .put("cleanup", cleanup.encoded())

    companion object {
        fun decode(json: JSONObject, name: String, relativeAssets: Boolean = false): GuestRecipe {
            val rootfs = json.optJSONObject("rootfs")?.let { decodeRecipeRootfs(it, name) }
            val packages = json.optJSONArray("packages")?.strings(256).orEmpty()
            require(packages.all { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9+._-]{0,127}")) }) { "Invalid package name" }
            val command = json.optJSONObject("packageInstall")?.let(GuestCommand::decode)
            require(packages.isEmpty() || command != null) { "A package install command is required" }
            return GuestRecipe(rootfs, packages, command,
                json.commands("prepare"), json.optJSONArray("files").objects(32) { GuestFile.decode(it, relativeAssets) },
                json.commands("setup"), json.commands("verify"), json.commands("cleanup"))
        }

        private fun JSONObject.commands(key: String) = optJSONArray(key).objects(32, GuestCommand::decode)
    }
}

internal data class GuestConfiguration(
    val launch: GuestLaunch = GuestLaunch(),
    val recipe: GuestRecipe? = null,
    val assetDigests: Map<String, String>? = null,
) {
    fun encode() = JSONObject().put("schema", if (assetDigests == null) 1 else 2)
        .put("launch", launch.encode()).put("install", recipe?.encode())
        .put("assetDigests", assetDigests?.let(::JSONObject))

    companion object {
        fun decode(json: JSONObject, name: String): GuestConfiguration {
            val schema = json.getInt("schema")
            require(schema in 1..2)
            val digests = if (schema == 2) json.getJSONObject("assetDigests").let { assets ->
                require(assets.length() <= 32)
                assets.keys().asSequence().associateWith { name ->
                    assets.getString(name).also {
                        require(name.startsWith("assets/") && validConfigPath(name) && configDigest.matches(it))
                    }
                }
            } else null
            val recipe = json.optJSONObject("install")?.let { GuestRecipe.decode(it, name, digests != null) }
            require(digests == null || recipe?.files.orEmpty().all { it.asset == null || it.asset in digests })
            return GuestConfiguration(GuestLaunch.decode(json.getJSONObject("launch")), recipe, digests)
        }
    }
}

internal data class GuestPreset(val id: String, val name: String, val configuration: GuestConfiguration) {
    val rootfs get() = checkNotNull(configuration.recipe?.rootfs)

    companion object {
        fun index(text: String): List<GuestPreset> {
            val index = JSONObject(text)
            require(index.getInt("schema") == 1) { "Unsupported preset index schema" }
            val entries = index.getJSONArray("presets")
            require(entries.length() in 1..64)
            return entries.objects(64, ::decode).also { presets ->
                require(presets.map(GuestPreset::id).distinct().size == presets.size) { "Duplicate preset ID" }
            }
        }

        fun decode(json: JSONObject): GuestPreset {
            require(json.getInt("schema") == 1) { "Unsupported guest preset schema" }
            val id = json.getString("id")
            val name = json.getString("name")
            require(presetId.matches(id) && name.length in 1..80 && name.none(Char::isISOControl))
            val config = json.optJSONObject("configuration")?.let { GuestConfiguration.decode(it, name) }
                ?: GuestConfiguration(GuestLaunch.decode(json, legacy = true), GuestRecipe.decode(json, name))
            require(config.recipe?.rootfs != null)
            return GuestPreset(id, name, config)
        }
    }
}

internal fun encodeRecipeRootfs(release: RootfsRelease) =
    JSONObject().put("source", release.distroId).put("version", release.version)
        .put("architecture", release.architecture.nameOnLinux)
        .put("url", release.url).put("sha256", release.digest).put("size", release.size)
        .put("redirectHosts", JSONArray(release.hosts.filter { it != URI(release.url).host }))

internal fun decodeRecipeRootfs(image: JSONObject, name: String): RootfsRelease {
    val distro = image.getString("source")
    require(distro.matches(Regex("[a-z0-9][a-z0-9.-]{0,31}")))
    val architecture = GuestArchitecture.entries.first { it.nameOnLinux == image.getString("architecture") }
    val version = image.getString("version")
    val digest = image.getString("sha256")
    val size = image.getLong("size")
    require(version.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,31}")) &&
        digest.matches(Regex("[a-f0-9]{64}")) && size in 1..(512L * 1024 * 1024)) { "Invalid preset rootfs metadata" }
    val url = URI(image.getString("url"))
    require(url.scheme == "https" && url.host != null && url.userInfo == null &&
        url.port in setOf(-1, 443) && url.fragment == null)
    val redirects = image.optJSONArray("redirectHosts")?.strings(8).orEmpty()
    require(redirects.all { it.matches(Regex("[a-zA-Z0-9.-]{1,253}")) })
    return RootfsRelease(distro, name, version, url.toString(), digest, size,
        (redirects + checkNotNull(url.host)).toSet(), architecture)
}

private fun List<GuestCommand>.encoded() = JSONArray(map(GuestCommand::encode))

private fun <T> JSONArray?.objects(limit: Int, decode: (JSONObject) -> T): List<T> =
    if (this == null) emptyList() else {
        require(length() <= limit)
        List(length()) { decode(getJSONObject(it)) }
    }

private fun JSONArray.strings(maximum: Int): List<String> {
    require(length() <= maximum)
    return List(length()) { getString(it).also { value -> require(value.length <= 4096 && '\u0000' !in value) } }
}

internal val presetId = Regex("[a-z0-9][a-z0-9-]{0,63}")

private fun guestPath(value: String): Boolean =
    value.startsWith('/') && value.length <= 1024 && value.none(Char::isISOControl) &&
        value.split('/').none { it == "." || it == ".." }
