package local.workspace.preset

import local.workspace.store.RootfsRelease
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

internal data class GuestCommand(
    val argv: List<String>,
    val environment: Map<String, String>,
    val workingDirectory: String,
) {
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

internal data class GuestFile(val path: String, val text: String?, val asset: String?, val replace: Boolean) {
    companion object {
        fun decode(json: JSONObject): GuestFile {
            val path = json.getString("path")
            val text = if (json.has("text")) json.getString("text") else null
            val asset = if (json.has("asset")) json.getString("asset") else null
            require(guestPath(path) && path != "/" && !path.endsWith('/') && (text == null) != (asset == null))
            require((text?.length ?: 0) <= 256 * 1024)
            require(asset == null || (asset.startsWith("presets/files/") &&
                asset.split('/').all { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) }))
            return GuestFile(path, text, asset, json.optBoolean("replace"))
        }
    }
}

internal enum class GuestActionKind { Terminal, Wayland }

internal data class GuestAction(val id: String, val label: String, val kind: GuestActionKind,
    val command: GuestCommand, val sessionBus: Boolean, val requiredFiles: List<String>) {
    companion object {
        fun decode(json: JSONObject): GuestAction {
            val id = json.getString("id")
            val label = json.getString("label")
            require(presetId.matches(id) && label.length in 1..80 && label.none(Char::isISOControl))
            val kind = when (json.getString("kind")) {
                "terminal" -> GuestActionKind.Terminal
                "wayland" -> GuestActionKind.Wayland
                else -> error("Unknown preset action kind")
            }
            val required = json.optJSONArray("requiresFiles")?.strings(32).orEmpty()
            require(required.all(::guestPath))
            return GuestAction(id, label, kind, GuestCommand.decode(json), json.optBoolean("dbusSession", true), required)
        }
    }
}

internal class GuestPreset private constructor(
    val id: String,
    val name: String,
    val rootfs: RootfsRelease,
    val packages: List<String>,
    val packageCommand: GuestCommand?,
    val prepare: List<GuestCommand>,
    val files: List<GuestFile>,
    val setup: List<GuestCommand>,
    val verify: List<GuestCommand>,
    val cleanup: List<GuestCommand>,
    val primaryAction: GuestAction?,
    val actions: List<GuestAction>,
    val showUserShell: Boolean,
    val showAdminShell: Boolean,
    private val json: JSONObject,
) {
    val launchActions get() = listOfNotNull(primaryAction) + actions
    val provisionSteps get() = prepare.size + files.size + setup.size + verify.size + cleanup.size +
        if (packageCommand == null) 0 else 1

    fun encode(): JSONObject = json

    companion object {
        fun index(text: String): List<GuestPreset> {
            val index = JSONObject(text)
            require(index.getInt("schema") == 1) { "Unsupported preset index schema" }
            val entries = index.getJSONArray("presets")
            require(entries.length() in 1..64)
            return List(entries.length()) { decode(entries.getJSONObject(it)) }.also { presets ->
                require(presets.map(GuestPreset::id).distinct().size == presets.size) { "Duplicate preset ID" }
            }
        }

        fun decode(json: JSONObject): GuestPreset {
            require(json.getInt("schema") == 1) { "Unsupported guest preset schema" }
            val id = json.getString("id")
            val name = json.getString("name")
            require(presetId.matches(id) && name.length in 1..80 &&
                name.none(Char::isISOControl))
            val image = json.getJSONObject("rootfs")
            val distro = image.getString("source")
            require(distro.matches(Regex("[a-z0-9][a-z0-9.-]{0,31}")))
            require(image.getString("architecture") == "aarch64")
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
            val release = RootfsRelease(distro, name, version, url.toString(), digest, size,
                (redirects + checkNotNull(url.host)).toSet())
            val packages = json.optJSONArray("packages")?.strings(256).orEmpty()
            require(packages.all { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9+._-]{0,127}")) }) { "Invalid package name" }
            val packageCommand = json.optJSONObject("packageInstall")?.let(GuestCommand::decode)
            require(packages.isEmpty() || packageCommand != null) { "A package install command is required" }
            val buttons = json.optJSONArray("actions")
            require((buttons?.length() ?: 0) <= 64)
            val listed = buttons?.let { List(it.length()) { index -> GuestAction.decode(it.getJSONObject(index)) } }.orEmpty()
            val primary = if (json.has("primaryAction")) json.optJSONObject("primaryAction")?.let(GuestAction::decode)
                else listed.firstOrNull()
            val actions = if (json.has("primaryAction")) listed else listed.drop(1)
            val ids = (listOfNotNull(primary) + actions).map(GuestAction::id)
            require(ids.distinct().size == ids.size) { "Duplicate action ID" }
            return GuestPreset(id, name, release, packages,
                packageCommand?.copy(argv = packageCommand.argv + packages), json.commands("prepare"),
                json.optJSONArray("files")?.let { array ->
                    require(array.length() <= 32)
                    List(array.length()) { GuestFile.decode(array.getJSONObject(it)) }
                }.orEmpty(), json.commands("setup"), json.commands("verify"), json.commands("cleanup"),
                primary, actions, json.optBoolean("showUserShell", true), json.optBoolean("showAdminShell", true), json)
        }

        private fun JSONObject.commands(key: String): List<GuestCommand> = optJSONArray(key)?.let { array ->
            require(array.length() <= 32)
            List(array.length()) { GuestCommand.decode(array.getJSONObject(it)) }
        }.orEmpty()
    }
}

private fun JSONArray.strings(maximum: Int): List<String> {
    require(length() <= maximum)
    return List(length()) { getString(it).also { value -> require(value.length <= 4096 && '\u0000' !in value) } }
}

private val presetId = Regex("[a-z0-9][a-z0-9-]{0,63}")

private fun guestPath(value: String): Boolean =
    value.startsWith('/') && value.length <= 1024 && value.none(Char::isISOControl) &&
        value.split('/').none { it == "." || it == ".." }
