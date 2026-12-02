package com.w57736e.walden.store

import android.util.AtomicFile
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.model.Settings
import com.w57736e.walden.model.StatisticsPreferences
import org.json.JSONObject
import java.io.File

internal class WorkspaceSettingsStore(files: File) {
    private val settingsFile = AtomicFile(File(files, "workspace.json"))
    private val oldProfiles = File(files, "profiles.json")
    private class Record(val defaults: Settings, val overrides: JSONObject) {
        val effective = mutableMapOf<String, Settings>()
    }
    private var cached: Record? = null

    private fun record(): Record = cached ?: readSettings().let { raw ->
        Record(Settings.decode(raw), overrides(raw)).also { cached = it }
    }

    private fun readSettings(): JSONObject {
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

    @Synchronized
    fun settings(distribution: Distribution? = null): Settings {
        val record = record()
        val override = distribution?.let { record.overrides.optJSONObject(it.id) } ?: return record.defaults
        return record.effective.getOrPut(distribution.id) {
            val effective = merge(record.defaults.encode(), override)
            effective.put("runtime", record.defaults.runtime.name)
            Settings.decode(effective)
        }
    }

    @Synchronized
    fun hasOverrides(distribution: Distribution): Boolean = record().overrides.has(distribution.id)

    @Synchronized
    fun legacyRuntime(id: String): String = record().overrides.optJSONObject(id)?.optString("runtime").orEmpty()

    private fun writableOverrides(record: Record): JSONObject = JSONObject(record.overrides.toString())

    @Synchronized
    fun save(settings: Settings, distribution: Distribution?) {
        val previous = record()
        val distributions = writableOverrides(previous)
        val defaults = previous.defaults.encode()
        val edited = settings.validate().encode()
        if (distribution != null) {
            val stored = distributions.optJSONObject(distribution.id) ?: JSONObject()
            val patch = updatePatch(defaults, merge(defaults, stored), edited, stored)
            if (patch.length() == 0) distributions.remove(distribution.id) else distributions.put(distribution.id, patch)
        }
        writeSettings(if (distribution == null) edited else defaults, distributions)
    }

    @Synchronized
    fun reset(distribution: Distribution) = removeOverride(distribution.id)

    @Synchronized
    fun removeOverride(id: String) {
        val record = record()
        if (!record.overrides.has(id)) return
        val distributions = writableOverrides(record)
        distributions.remove(id)
        writeSettings(record.defaults.encode(), distributions)
    }

    @Synchronized
    fun scopeCachedDriver(id: String, compatible: List<Distribution>) {
        val record = record()
        val defaults = record.defaults
        if (defaults.mesaPackage != id) return
        val entries = writableOverrides(record)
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
        val record = record()
        val existing = record.defaults
        val defaults = if (existing.mesaPackage == id) existing.copy(mesaPackage = "") else existing
        val entries = writableOverrides(record)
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
        cached = Record(Settings.decode(defaults), overrides)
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

    private companion object {
        val nestedSettings = setOf("desktop", "devices", "chrootDevices", "graphicsTuning")
    }
}
