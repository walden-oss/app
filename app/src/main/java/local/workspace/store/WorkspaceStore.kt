package local.workspace.store

import local.workspace.R
import local.workspace.tr

import android.system.Os
import android.os.Process
import android.util.AtomicFile
import local.workspace.model.Appearance
import local.workspace.model.Distribution
import local.workspace.model.ExternalRootfs
import local.workspace.model.GuestRelease
import local.workspace.model.GuestAccount
import local.workspace.model.defaultGuestUsername
import local.workspace.model.validGuestUsername
import local.workspace.model.GuestArchitecture
import local.workspace.model.Settings
import local.workspace.model.StatisticsPreferences
import local.workspace.model.RuntimeMode
import local.workspace.preset.GuestConfiguration
import local.workspace.preset.GuestPreset
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.tukaani.xz.XZInputStream
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.FileTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

internal data class SessionLogEntry(val time: Long, val distribution: String, val text: String, val distributionId: String? = null)

internal class WorkspaceStore(files: File, private val nativeDirectory: File,
    private val eraseManagedRootfs: (String) -> Unit = {}) {
    private val appearanceFile = AtomicFile(File(files, "appearance.json"))
    private val probeFile = AtomicFile(File(files, "probe-settings.json"))
    private val settingsFile = AtomicFile(File(files, "workspace.json"))
    private val oldProfiles = File(files, "profiles.json")
    private val distros = File(files, "distros").apply { mkdirs() }
    private val removedPrefix = ".removed-"
    private val selection = AtomicFile(File(files, "selected-distro"))
    private val sessionLog = AtomicFile(File(files, "last-session.log"))
    private val pendingInstall = AtomicFile(File(files, "rootfs-install.json"))
    val installTranscript = InstallTranscript(File(files, "rootfs-install.log"))
    val images = RootfsImages(files)

    @Synchronized
    fun pendingRootfs(): InstallCheckpoint? = pendingInstall.readOrNull()?.let { InstallCheckpoint.decode(JSONObject(it)) }

    @Synchronized
    fun rememberRootfs(checkpoint: InstallCheckpoint) = pendingInstall.write(checkpoint.encode().toString())

    @Synchronized
    fun forgetRootfs(install: RootfsInstall) {
        if (pendingRootfs()?.plan?.generation == install.generation) pendingInstall.delete()
    }


    private val logHistory = AtomicFile(File(files, "session-history.json"))

    fun lastLog(): String = runCatching { sessionLog.readFully().toString(Charsets.UTF_8).takeLast(logLimit) }
        .getOrDefault("")

    @Synchronized
    fun logs(): List<SessionLogEntry> {
        val history = logHistory.readOrNull()?.let(::JSONArray)
        if (history == null) return lastLog().takeIf(String::isNotBlank)?.let {
            listOf(SessionLogEntry(sessionLog.baseFile.lastModified(), "", it))
        }.orEmpty()
        return List(minOf(history.length(), logCount)) { index ->
            val entry = history.getJSONObject(index)
            SessionLogEntry(entry.getLong("time"), entry.getString("distribution"), entry.getString("text"),
                entry.optString("distributionId").takeIf(String::isNotBlank))
        }
    }

    @Synchronized
    fun saveLog(entry: SessionLogEntry): List<SessionLogEntry> {
        val latest = entry.copy(text = entry.text.takeLast(logLimit))
        val history = (listOf(latest) + logs()).take(logCount)
        val json = JSONArray(history.map { JSONObject().put("time", it.time)
            .put("distribution", it.distribution).put("text", it.text).put("distributionId", it.distributionId) })
        logHistory.write(json.toString())
        sessionLog.write(latest.text)
        return history
    }

    private fun AtomicFile.readOrNull(): String? = try {
        readFully().toString(Charsets.UTF_8)
    } catch (_: java.io.FileNotFoundException) {
        null
    }

    private fun AtomicFile.write(text: String) {
        val output = startWrite()
        try {
            output.write(text.toByteArray(Charsets.UTF_8))
            finishWrite(output)
        } catch (error: Exception) {
            failWrite(output)
            throw error
        }
    }

    fun appearance(): Appearance = appearanceFile.readOrNull()?.let { Appearance.decode(JSONObject(it)) } ?: Appearance()

    @Synchronized
    fun saveAppearance(value: Appearance) = appearanceFile.write(value.encode().toString())

    fun probeSettings(defaults: Settings): Settings =
        probeFile.readOrNull()?.let { Settings.decode(JSONObject(it)) } ?: defaults

    @Synchronized
    fun saveProbeSettings(value: Settings) = probeFile.write(value.validate().copy(retainedProbeProfiles = emptyList()).encode().toString())

    private fun settingsRecord(): JSONObject {
        if (settingsFile.baseFile.isFile || File(settingsFile.baseFile.path + ".bak").isFile)
            return JSONObject(settingsFile.readFully().toString(Charsets.UTF_8)).apply {
                fun migrateDesktop(settings: JSONObject?) {
                    val desktop = settings?.optJSONObject("desktop") ?: return
                    StatisticsPreferences.migrateDetails(desktop)
                    if (desktop.has("backShowsKeyboard")) {
                        if (!desktop.has("backAction"))
                            desktop.put("backAction", if (desktop.optBoolean("backShowsKeyboard")) "Keyboard" else "Backspace")
                        desktop.remove("backShowsKeyboard")
                    }
                }
                migrateDesktop(this)
                optJSONObject("distributionSettings")?.let { entries ->
                    entries.keys().forEach { migrateDesktop(entries.optJSONObject(it)) }
                }
            }
        if (!oldProfiles.isFile || oldProfiles.length() > 524288) return Settings().encode()
        val profiles = JSONObject(oldProfiles.readText()).getJSONArray("profiles")
        require(profiles.length() in 1..500)
        return Settings(retainedProbeProfiles = List(profiles.length()) { profiles.getJSONObject(it).toString() }).encode()
    }

    fun settings(distribution: Distribution? = null): Settings {
        val record = settingsRecord()
        val defaults = Settings.decode(record)
        val override = distribution?.let { overrides(record).optJSONObject(it.id) }
        if (override == null) return defaults
        val effective = merge(defaults.encode(), override)
        effective.put("runtime", defaults.runtime.name)
        return Settings.decode(effective)
    }

    fun hasOverrides(distribution: Distribution): Boolean =
        overrides(settingsRecord()).has(distribution.id)

    @Synchronized
    fun save(settings: Settings, distribution: Distribution?) {
        val previous = settingsRecord()
        val distributions = overrides(previous)
        val defaults = Settings.decode(previous).encode()
        val edited = settings.validate().encode()
        if (distribution != null) {
            val stored = distributions.optJSONObject(distribution.id) ?: JSONObject()
            val patch = updatePatch(defaults, merge(defaults, stored), edited, stored)
            if (patch.length() == 0) distributions.remove(distribution.id) else distributions.put(distribution.id, patch)
        }
        writeSettings(if (distribution == null) edited else defaults, distributions)
    }

    @Synchronized
    fun reset(distribution: Distribution) {
        val record = settingsRecord()
        val distributions = overrides(record)
        distributions.remove(distribution.id)
        writeSettings(Settings.decode(record).encode(), distributions)
    }

    @Synchronized
    fun scopeCachedDriver(id: String, compatible: List<Distribution>) {
        val record = settingsRecord()
        val defaults = Settings.decode(record)
        if (defaults.mesaPackage != id) return
        val entries = overrides(record)
        for (distribution in compatible) {
            val patch = entries.optJSONObject(distribution.id) ?: JSONObject()
            if (!patch.has("mesaPackage")) {
                patch.put("mesaPackage", id)
                entries.put(distribution.id, patch)
            }
        }
        writeSettings(defaults.copy(mesaPackage = "").encode(), entries)
    }

    @Synchronized
    fun forgetDriver(id: String) {
        val record = settingsRecord()
        val existing = Settings.decode(record)
        val defaults = if (existing.mesaPackage == id) existing.copy(mesaPackage = "") else existing
        val entries = overrides(record)
        for (key in entries.keys().asSequence().toList()) {
            val override = entries.optJSONObject(key) ?: continue
            if (override.optString("mesaPackage") == id) {
                if (defaults.mesaPackage.isEmpty()) override.remove("mesaPackage") else override.put("mesaPackage", "")
                if (override.length() == 0) entries.remove(key)
            }
        }
        writeSettings(defaults.encode(), entries)
    }

    private fun writeSettings(defaults: JSONObject, overrides: JSONObject) {
        defaults.put("distributionSettings", overrides)
        defaults.put("settingsOverrideVersion", 2)
        settingsFile.write(defaults.toString(2))
    }

    private fun overrides(record: JSONObject): JSONObject {
        val entries = record.optJSONObject("distributionSettings") ?: return JSONObject()
        if (record.optInt("settingsOverrideVersion") == 2) return entries
        // Older builds stored whole values for their limited set of distro options.
        val defaults = Settings.decode(record).encode()
        return JSONObject().apply {
            for (id in entries.keys()) {
                val value = entries.optJSONObject(id) ?: continue
                val patch = updatePatch(defaults, defaults, merge(defaults, value), JSONObject())
                if (patch.length() != 0) put(id, patch)
            }
        }
    }

    private fun merge(base: JSONObject, patch: JSONObject): JSONObject = JSONObject().apply {
        for (key in base.keys()) {
            val fallback = base.get(key)
            val changed = patch.opt(key)
            put(key, if (key in nestedSettings && fallback is JSONObject && changed is JSONObject)
                merge(fallback, changed) else changed ?: fallback)
        }
    }

    private fun updatePatch(defaults: JSONObject, current: JSONObject, edited: JSONObject, stored: JSONObject): JSONObject =
        JSONObject().apply {
            for (key in edited.keys()) {
                if (key == "schema" || key == "probeProfiles") continue
                val fallback = defaults.get(key)
                val value = edited.get(key)
                val prior = current.get(key)
                if (key in nestedSettings && fallback is JSONObject && prior is JSONObject && value is JSONObject) {
                    val children = updatePatch(fallback, prior, value, stored.optJSONObject(key) ?: JSONObject())
                    if (children.length() != 0) put(key, children)
                } else if (sameValue(prior, value)) {
                    if (stored.has(key)) put(key, stored.get(key))
                } else if (!sameValue(fallback, value)) put(key, value)
            }
        }

    private fun sameValue(a: Any, b: Any): Boolean = if (a is JSONObject && b is JSONObject)
        a.length() == b.length() && a.keys().asSequence().all { b.has(it) && sameValue(a.get(it), b.get(it)) }
    else a == b

    @Synchronized
    fun distributions(): List<Distribution> = distros.listFiles().orEmpty()
        .filter { validId(it.name) && File(it, "metadata.json").isFile }
        .map {
            val info = JSONObject(File(it, "metadata.json").readText())
            val external = info.optJSONObject("external")?.let { source ->
                ExternalRootfs(source.getString("path"), source.getString("user"), source.getInt("uid"), source.getString("home"),
                    GuestRelease.decode(source.optJSONObject("release")))
            }
            val storageId = info.optString("storageId", it.name)
            require(validId(storageId))
            val root = File(distros, "$storageId/rootfs")
            val baseline = if (external != null) external.release else GuestRelease.read(root)
            val detected = GuestRelease.decode(info.optJSONObject("detectedRelease"))
            val release = (baseline ?: detected)?.let {
                if (detected != null && it.id == detected.id && it.version == detected.version)
                    it.copy(reportedVersion = detected.reportedVersion ?: it.reportedVersion)
                else it
            }
            val legacyLinks = external == null && Files.isDirectory(File(root, ".l2s").toPath(), NOFOLLOW_LINKS)
            val configured = info.optJSONObject("configuration")
            val storedName = info.getString("name")
            val name = if (storedName == "Fedora 45 \u00b7 Niri" &&
                configured?.optJSONObject("install")?.optJSONObject("rootfs")?.optString("source") == "fedora" &&
                configured?.optJSONObject("launch")?.optString("primaryId") == "niri") "Fedora 45 (Niri)" else storedName
            val savedRuntime = info.optString("runtime").ifEmpty {
                if (configured == null) overrides(settingsRecord()).optJSONObject(it.name)?.optString("runtime").orEmpty() else ""
            }
            val distribution = Distribution(it.name, name, external, release,
                image = info.optJSONObject("image")?.let(RootfsImage::decode), storageId = storageId, legacyLinks = legacyLinks,
                architecture = if (external == null) GuestArchitecture.detect(root) else null,
                runtimePin = savedRuntime.takeIf(String::isNotEmpty)?.let(RuntimeMode::valueOf),
                guestUsername = info.optString("guestUsername",
                    if (info.optBoolean("managedUser", info.has("preset"))) "workspace-${Process.myUid()}" else defaultGuestUsername),
                installRuntimePackages = info.optBoolean("installRuntimePackages"))
            val configuration = configured?.let { GuestConfiguration.decode(it, name) }
                ?: info.optJSONObject("preset")?.let(GuestPreset::decode)?.configuration
                ?: migrateLegacyDesktop(distribution, root, settings(distribution))
            if (configured == null) {
                info.put("configuration", configuration.encode()).put("guestUsername", distribution.guestUsername)
                    .put("runtime", distribution.runtimePin?.name)
                info.remove("preset")
                metadata(it.name).write(info.toString())
            }
            distribution.copy(configuration = configuration)
        }
        .sortedBy { it.name.lowercase() }

    fun selected(distributions: List<Distribution>): Distribution? {
        val id = runCatching { selection.readFully().toString(Charsets.UTF_8) }.getOrNull()
        return distributions.firstOrNull { it.id == id } ?: distributions.firstOrNull()
    }

    fun select(distribution: Distribution) {
        val output = selection.startWrite()
        try {
            output.write(distribution.id.toByteArray(Charsets.UTF_8))
            selection.finishWrite(output)
        } catch (error: Exception) {
            selection.failWrite(output)
            throw error
        }
    }

    fun rootfs(distribution: Distribution): File {
        require(validId(distribution.id) && validId(distribution.storageId))
        distribution.external?.let { return File(it.path) }
        return File(distros, "${distribution.storageId}/rootfs").also { require(Files.isDirectory(it.toPath(), NOFOLLOW_LINKS)) }
    }

    private fun metadata(id: String): AtomicFile {
        require(validId(id))
        return AtomicFile(File(distros, "$id/metadata.json"))
    }

    @Synchronized
    fun saveReadinessRelease(distribution: Distribution, detected: GuestRelease?, version: String?): GuestRelease? {
        val release = detected ?: distribution.release ?: return null
        val updated = release.copy(reportedVersion = version ?: release.reportedVersion
            ?: distribution.release?.takeIf { it.id == release.id && it.version == release.version }?.reportedVersion)
        if (updated == distribution.release) return updated
        val file = metadata(distribution.id)
        val data = file.readOrNull()?.let(::JSONObject) ?: return null
        if (data.optString("storageId", distribution.id) != distribution.storageId) return null
        file.write(data.put("detectedRelease", updated.encode()).toString())
        return updated
    }

    @Synchronized
    fun saveConfiguration(distribution: Distribution, configuration: GuestConfiguration) {
        val file = metadata(distribution.id)
        val data = JSONObject(checkNotNull(file.readOrNull()))
        val validated = GuestConfiguration.decode(configuration.encode(), data.getString("name"))
        file.write(data.put("configuration", validated.encode()).toString())
    }

    @Synchronized
    fun pinRuntime(distribution: Distribution, runtime: RuntimeMode?) {
        require(!distribution.chrootOnly && !distribution.prootOnly)
        val file = metadata(distribution.id)
        val data = JSONObject(checkNotNull(file.readOrNull()))
        file.write(data.put("runtime", runtime?.name).toString())
    }

    @Synchronized
    fun attach(name: String, source: ExternalRootfs): Distribution {
        require(name.isNotBlank() && name.trim().length <= 80) { tr(R.string.text_distribution_name_must_be_1_to_80_characters) }
        val current = distributions().firstOrNull { row ->
            row.external?.let { it.path == source.path && it.user == source.user } == true
        }
        val entry = current?.copy(name = name.trim(), external = source, release = source.release)
            ?: Distribution(UUID.randomUUID().toString(), name.trim(), source)
        val directory = File(distros, entry.id).apply { mkdirs() }
        val metadata = AtomicFile(File(directory, "metadata.json"))
        val output = metadata.startWrite()
        try {
            val data = JSONObject().put("name", entry.name).put("external", JSONObject()
                .put("path", source.path).put("user", source.user).put("uid", source.uid).put("home", source.home)
                .put("release", source.release?.encode())).put("configuration", entry.configuration.encode())
            output.write(data.toString().toByteArray(Charsets.UTF_8))
            metadata.finishWrite(output)
        } catch (error: Exception) {
            metadata.failWrite(output)
            throw error
        }
        return entry
    }

    @Synchronized
    fun remove(distribution: Distribution) {
        require(validId(distribution.id))
        val current = distributions().firstOrNull { it.id == distribution.id } ?: return
        require(current.storageId == distribution.storageId &&
            current.external?.path == distribution.external?.path &&
            current.external?.user == distribution.external?.user)
        require(pendingRootfs()?.plan?.targetId != current.id)
        val source = File(distros, current.id).toPath()
        require(Files.isDirectory(source, NOFOLLOW_LINKS))
        Files.move(source, File(distros, "$removedPrefix${current.id}").toPath(), ATOMIC_MOVE)
        purgeRemoved()
    }

    @Synchronized
    fun purgeRemoved() {
        val removed = distros.listFiles().orEmpty().filter {
            it.name.startsWith(removedPrefix) && validId(it.name.removePrefix(removedPrefix)) &&
                Files.isDirectory(it.toPath(), NOFOLLOW_LINKS)
        }
        if (removed.isEmpty()) return
        val installed = distributions()
        for (entry in removed) {
            val id = entry.name.removePrefix(removedPrefix)
            val metadata = entry.toPath().resolve("metadata.json")
            if (Files.isRegularFile(metadata, NOFOLLOW_LINKS)) {
                val data = JSONObject(Files.newBufferedReader(metadata).use { it.readText() })
                val storageId = data.optString("storageId", id)
                if (!data.has("external") && storageId != id && validId(storageId) &&
                    installed.none { it.id == storageId || it.storageId == storageId }) {
                    removeManagedTree(File(distros, storageId).toPath())
                }
            }
            val record = settingsRecord()
            val settings = overrides(record)
            if (installed.none { it.id == id } && settings.remove(id) != null)
                writeSettings(Settings.decode(record).encode(), settings)
            removeManagedTree(entry.toPath())
        }
    }

    fun install(plan: RootfsInstall, archive: File, nameservers: List<String>,
                provision: (Distribution, File) -> Unit = { _, _ -> },
                onPublish: () -> Unit = {}): Distribution {
        require(plan.name.isNotBlank() && plan.name.length <= 80) { tr(R.string.text_distribution_name_must_be_1_to_80_characters) }
        require(validId(plan.generation) && validId(plan.logicalId))
        val entries = distributions()
        val current = entries.firstOrNull { it.id == plan.logicalId }
        if (current?.storageId == plan.generation) {
            removeRetired(plan)
            return current
        }
        if (plan.targetId != null) {
            require(current != null && current.external == null && current.storageId == plan.retiredStorageId) {
                tr(R.string.workspace_reset_container_changed)
            }
        } else require(current == null)
        require(entries.none { it.id == plan.generation || it.storageId == plan.generation })
        val generation = File(distros, plan.generation).toPath()
        // A failed or interrupted script can have side effects. Resume from a fresh unpack of the verified image.
        removeManagedTree(generation)
        Files.createDirectory(generation)
        var publishing = false
        var failure: Throwable? = null
        try {
            val root = Files.createDirectory(generation.resolve("rootfs"))
            archive.inputStream().buffered().use { extract(it, root) }
            for (directory in listOf("dev", "tmp", "proc", "root", "run")) {
                val path = root.resolve(directory)
                if (!Files.exists(path, NOFOLLOW_LINKS)) Files.createDirectory(path)
                require(Files.isDirectory(path, NOFOLLOW_LINKS)) { tr(R.string.text_1_must_be_a_directory, directory) }
            }
            Os.chmod(root.resolve("tmp").toString(), 0x3ff)
            require(listOf("bin/sh", "usr/bin/sh", "bin/bash", "usr/bin/bash").any {
                Files.exists(root.resolve(it), NOFOLLOW_LINKS)
            }) { tr(R.string.text_archive_does_not_contain_a_linux_shell) }
            val release = GuestRelease.read(root.toFile())
            require(plan.expectedDistro == null || release?.id == plan.expectedDistro) {
                tr(R.string.workspace_reset_wrong_distribution)
            }
            if (nameservers.isNotEmpty()) configureDns(root, nameservers)
            val username = plan.guestUsername ?: current?.guestUsername ?: defaultGuestUsername
            if (username.isNotEmpty()) guestAccount(root, username)
            val distribution = Distribution(plan.logicalId, plan.name.trim(), release = release,
                configuration = plan.configuration, image = plan.image, storageId = plan.generation,
                architecture = GuestArchitecture.detect(root.toFile()), runtimePin = plan.runtimePin, guestUsername = username,
                installRuntimePackages = plan.installRuntimePackages)
            require(!distribution.prootOnly || plan.runtimePin in listOf(null, RuntimeMode.Auto, RuntimeMode.PRoot)) {
                tr(R.string.container_runtime_incompatible)
            }
            if (plan.configuration.recipe != null || plan.installRuntimePackages) provision(distribution, root.toFile())
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            onPublish()
            val metadata = JSONObject().put("name", distribution.name).put("configuration", plan.configuration.encode())
                .put("image", plan.image.encode()).put("storageId", distribution.storageId)
                .put("runtime", plan.runtimePin?.name).put("guestUsername", username)
                .put("installRuntimePackages", plan.installRuntimePackages)
            val registration = AtomicFile(File(distros, "${distribution.id}/metadata.json"))
            publishing = true
            registration.write(metadata.toString())
            check(registration.readOrNull()?.let { JSONObject(it).optString("storageId") } == plan.generation)
            removeRetired(plan)
            return distribution
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            if (!publishing) {
                runCatching { removeManagedTree(generation) }.onFailure { cleanup ->
                    failure?.addSuppressed(cleanup) ?: throw cleanup
                }
            }
        }
    }

    fun publishedRootfs(plan: RootfsInstall): Distribution? =
        distributions().firstOrNull { it.id == plan.logicalId && it.storageId == plan.generation }
            ?.also { removeRetired(plan) }

    fun discardInstall(plan: RootfsInstall) {
        if (validId(plan.generation) && distributions().none { it.id == plan.generation || it.storageId == plan.generation })
            removeManagedTree(File(distros, plan.generation).toPath())
        images.partial(plan.image).delete()
        forgetRootfs(plan)
        installTranscript.reset()
    }

    private fun removeRetired(plan: RootfsInstall) {
        val retired = plan.retiredStorageId ?: return
        if (!validId(retired) || retired == plan.generation || distributions().any {
            it.storageId == retired || (it.id == retired && it.id != plan.targetId)
        }) return
        val directory = File(distros, retired).toPath()
        // The original generation can share its directory with the logical settings key and metadata.
        if (retired == plan.targetId) {
            runCatching { removeManagedTree(directory, rootfsOnly = true) }
            runCatching { removeTree(directory.resolve("shm")) }
        } else {
            runCatching { removeManagedTree(directory) }
        }
    }

    private fun removeManagedTree(directory: Path, rootfsOnly: Boolean = false) {
        val tree = if (rootfsOnly) directory.resolve("rootfs") else directory
        try {
            removeTree(tree)
        } catch (error: Exception) {
            val mayRequireRoot = error is java.nio.file.FileSystemException ||
                (error is android.system.ErrnoException && error.errno in setOf(android.system.OsConstants.EACCES, android.system.OsConstants.EPERM))
            if (!mayRequireRoot || !Files.isDirectory(directory.resolve("rootfs"), NOFOLLOW_LINKS)) throw error
            eraseManagedRootfs(directory.fileName.toString())
            removeTree(tree)
        }
    }

    private fun removeTree(path: Path) {
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
            val mode = Os.lstat(path.toString()).st_mode and 0xfff
            // Some distribution packages set managed directories, including /, to 0555.
            if (mode and 0x1c0 != 0x1c0) Os.chmod(path.toString(), mode or 0x1c0)
            Files.newDirectoryStream(path).use { children -> children.forEach(::removeTree) }
        }
        Files.deleteIfExists(path)
    }

    private fun configureDns(root: Path, nameservers: List<String>) {
        val etc = root.resolve("etc")
        if (!Files.isDirectory(etc, NOFOLLOW_LINKS)) return
        val resolv = etc.resolve("resolv.conf")
        if (Files.isSymbolicLink(resolv)) Files.delete(resolv)
        if (!Files.exists(resolv, NOFOLLOW_LINKS) ||
            (Files.isRegularFile(resolv, NOFOLLOW_LINKS) && Files.size(resolv) == 0L)) {
            Files.newBufferedWriter(resolv).use { writer ->
                writer.write(nameservers.joinToString("\n", postfix = "\n") { "nameserver $it" })
            }
        }
    }

    @Synchronized
    fun sessionAccount(distribution: Distribution, username: String, prepare: Boolean = true): GuestAccount? {
        if (distribution.external != null) return null
        if (distribution.guestUsername.isEmpty()) return null
        val name = username.ifEmpty { distribution.guestUsername }
        val root = rootfs(distribution).toPath()
        val temporary = root.resolve("tmp")
        if (prepare && Files.isDirectory(temporary, NOFOLLOW_LINKS) && Os.lstat(temporary.toString()).st_mode and 0xfff != 0x3ff)
            Os.chmod(temporary.toString(), 0x3ff)
        return guestAccount(root, name, prepare)
    }

    private fun guestAccount(root: Path, username: String, prepare: Boolean = true): GuestAccount {
        require(validGuestUsername(username)) { tr(R.string.guest_username_invalid) }
        val directory = root.resolve("etc")
        require(Files.isDirectory(directory, NOFOLLOW_LINKS)) { tr(R.string.guest_account_database) }
        val passwd = directory.resolve("passwd")
        val group = directory.resolve("group")
        val entries = readAccountTable(passwd)
        val uid = Process.myUid()
        val existing = entries.filter { it.substringBefore(':') == username }
        require(existing.size <= 1) { tr(R.string.guest_account_invalid, username) }
        val byUid = entries.filter { it.split(':').getOrNull(2)?.toIntOrNull() == uid }
        val managed = byUid.singleOrNull()?.split(':')?.takeIf { parts ->
            parts.size == 7 && parts[1] == "x" && parts[3] == uid.toString() &&
                parts[4] == "Workspace Guest" && parts[6] == "/bin/sh" &&
                (parts[5] == "/root" || (parts[5].startsWith("/home/") && validGuestUsername(parts[5].removePrefix("/home/"))))
        }
        val owned = managed?.joinToString(":")
        if (existing.isNotEmpty() && (existing.single() != owned || managed?.get(5) != "/root")) {
            val parts = existing.single().split(':')
            val guestUid = parts.getOrNull(2)?.toIntOrNull()
            val guestGid = parts.getOrNull(3)?.toIntOrNull()
            val home = parts.getOrNull(5)
            require(parts.size == 7 && guestUid != null && guestUid > 0 && guestGid != null && guestGid > 0 &&
                home != null && home.startsWith('/') && home.split('/').none { it == "." || it == ".." } &&
                home.none(Char::isISOControl)) { tr(R.string.guest_account_invalid, username) }
            return GuestAccount(username, guestUid, guestGid, home)
        }
        require(byUid.isEmpty() || owned != null) { tr(R.string.guest_account_uid_taken, uid) }
        val previousName = managed?.first()
        val home = managed?.get(5)?.takeUnless { it == "/root" } ?: "/home/$username"
        if (!prepare) return GuestAccount(username, uid, uid, home)
        val homePath = root.resolve(home.drop(1))
        val createHome = !Files.exists(homePath, NOFOLLOW_LINKS)
        safeParents(root, homePath)
        if (createHome) Os.chmod(homePath.toString(), 0x1c0)

        val groups = readAccountTable(group)
        val groupNames = groups.map { it.substringBefore(':') }.toSet()
        val groupIds = groups.mapNotNull { it.split(':').getOrNull(2)?.toIntOrNull() }.toSet()
        val previousGroup = "$previousName:x:$uid:"
        val guestGroups = groups.map { if (it == previousGroup && username !in groupNames) "$username:x:$uid:" else it } +
            buildList {
                if (uid !in groupIds && username !in groupNames) add("$username:x:$uid:")
                if (3003 !in groupIds && "android-inet" !in groupNames) add("android-inet:x:3003:")
            }
        if (guestGroups != groups) writeAccountTable(group, guestGroups)
        val row = "$username:x:$uid:$uid:Workspace Guest:$home:/bin/sh"
        writeAccountTable(passwd, if (owned == null) entries + row else entries.map { if (it == owned) row else it })
        return GuestAccount(username, uid, uid, home)
    }

    private fun readAccountTable(path: Path): List<String> {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { tr(R.string.guest_account_database) }
        return Files.newByteChannel(path, setOf(READ, NOFOLLOW_LINKS)).use { channel ->
            val data = java.nio.channels.Channels.newInputStream(channel).readNBytes(65537)
            require(data.size <= 65536 && 0.toByte() !in data) { tr(R.string.guest_account_database) }
            data.decodeToString().lineSequence().filter(String::isNotEmpty).toList()
        }
    }

    private fun writeAccountTable(path: Path, lines: List<String>) {
        val mode = Os.lstat(path.toString()).st_mode and 0x1ff
        val temp = Files.createTempFile(path.parent, ".walden-account-", ".tmp")
        try {
            Files.write(temp, lines)
            Os.chmod(temp.toString(), mode)
            Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun extract(archive: InputStream, root: Path) {
        val source = BufferedInputStream(archive)
        source.mark(6)
        val header = source.readNBytes(6)
        source.reset()
        val input = when {
            GzipCompressorInputStream.matches(header, header.size) -> GZIPInputStream(source)
            XZCompressorInputStream.matches(header, header.size) -> XZInputStream(source, 128 * 1024)
            BZip2CompressorInputStream.matches(header, header.size) -> BZip2CompressorInputStream(source)
            else -> source
        }
        val pendingLinks = mutableListOf<Pair<Path, Path>>()
        val directories = mutableMapOf<Path, Pair<Int, FileTime>>()
        var files = 0
        var expanded = 0L
        TarArchiveInputStream(input).use { tar ->
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val entry = tar.nextEntry ?: break
                if (entry.name == "." || entry.name == "./") continue
                require(++files <= 300000 && entry.size in 0..(4L * 1024 * 1024 * 1024 - expanded)) {
                    "Root filesystem archive exceeds the unpacked size limit"
                }
                expanded += entry.size
                val destination = entryPath(root, entry.name)
                safeParents(root, destination.parent)
                when {
                    entry.isDirectory -> {
                        if (!Files.exists(destination, NOFOLLOW_LINKS)) Files.createDirectory(destination)
                        require(Files.isDirectory(destination, NOFOLLOW_LINKS)) { tr(R.string.text_another_archive_entry_occupies_this_directory) }
                        directories[destination] = entry.mode to entry.lastModifiedTime
                    }
                    entry.isSymbolicLink -> Files.createSymbolicLink(destination, Path.of(entry.linkName))
                    entry.isLink -> pendingLinks += destination to entryPath(root, entry.linkName)
                    entry.isFile -> {
                        Files.newOutputStream(destination, java.nio.file.StandardOpenOption.CREATE_NEW,
                            java.nio.file.StandardOpenOption.WRITE).use { tar.copyTo(it) }
                        Os.chmod(destination.toString(), (entry.mode and 0x1ff) or 0x180)
                        Files.setLastModifiedTime(destination, entry.lastModifiedTime)
                    }
                }
            }
        }
        restoreHardLinks(root, pendingLinks)
        for ((directory, attributes) in directories.entries.sortedByDescending { it.key.nameCount }) {
            val (mode, modified) = attributes
            Os.chmod(directory.toString(), (mode and 0x3ff) or 0x1c0)
            Files.setLastModifiedTime(directory, modified)
        }
    }

    private fun restoreHardLinks(root: Path, pending: List<Pair<Path, Path>>) {
        if (pending.isEmpty()) return
        val links = pending.toMap()
        require(links.size == pending.size) { tr(R.string.text_invalid_hard_link_target) }
        val sources = links.mapValues { (_, origin) ->
            var target = origin
            val visited = mutableSetOf<Path>()
            while (target in links) {
                require(visited.add(target)) { tr(R.string.text_invalid_hard_link_target) }
                target = links.getValue(target)
            }
            safeParents(root, target.parent)
            require(Files.isRegularFile(target, NOFOLLOW_LINKS)) { tr(R.string.text_invalid_hard_link_target) }
            target
        }
        val helper = File(nativeDirectory, "libwalden_archive_links.so")
        val process = ProcessBuilder(helper.path, root.toString())
            .redirectErrorStream(true).start()
        try {
            val write = runCatching {
                process.outputStream.buffered().use { output ->
                    for ((destination, source) in sources) {
                        require(!Files.exists(destination, NOFOLLOW_LINKS)) { tr(R.string.text_invalid_hard_link_target) }
                        for (entry in listOf(source, destination)) {
                            output.write(root.relativize(entry).toString().encodeToByteArray())
                            output.write(0)
                        }
                    }
                }
            }
            check(process.waitFor(90, TimeUnit.SECONDS)) { tr(R.string.text_invalid_hard_link_target) }
            check(process.exitValue() == 0) {
                process.inputStream.bufferedReader().use { it.readText().trim() }.ifEmpty {
                    tr(R.string.text_invalid_hard_link_target)
                }
            }
            write.getOrThrow()
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun entryPath(root: Path, name: String): Path {
        val relative = Path.of(name)
        require(!relative.isAbsolute && relative.none { it.toString() == ".." }) { tr(R.string.text_archive_entry_escapes_the_root_filesystem) }
        return root.resolve(relative).normalize().also { require(it != root && it.startsWith(root)) }
    }

    private fun safeParents(root: Path, destination: Path) {
        var cursor = root
        for (element in root.relativize(destination)) {
            cursor = cursor.resolve(element)
            if (!Files.exists(cursor, NOFOLLOW_LINKS)) Files.createDirectory(cursor)
            require(Files.isDirectory(cursor, NOFOLLOW_LINKS)) { tr(R.string.text_archive_directory_traverses_a_symbolic_link) }
        }
    }

    private fun validId(id: String) = Regex("[a-z0-9-]{1,48}").matches(id)

    companion object {
        const val logLimit = 120_000
        private const val logCount = 12
        private val nestedSettings = setOf("desktop", "devices", "chrootDevices", "graphicsTuning")
    }
}
