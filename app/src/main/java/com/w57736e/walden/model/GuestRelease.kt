package com.w57736e.walden.model

import org.json.JSONObject
import java.io.File
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ

internal data class GuestRelease(val id: String, val version: String, val codename: String, val label: String,
    val reportedVersion: String? = null) {
    val displayVersion get() = reportedVersion ?: version
    val target: String? get() = when (id) {
        "alpine" -> version.split('.').take(2).joinToString(".").takeIf { it.contains('.') }?.let { "alpine_$it" }
        "fedora" -> version.takeIf { it.isNotEmpty() }?.let { "fedora_$it" }
        "debian" -> if (version.isEmpty()) "debian_testing" else codename.takeIf { it.isNotEmpty() }?.let { "debian_$it" }
        "ubuntu", "deepin" -> codename.takeIf { it.isNotEmpty() }?.let { "${id}_$it" }
        "arch" -> "archlinux"
        "opensuse-tumbleweed" -> "opensuse_tumbleweed"
        else -> id
    }

    fun encode() = JSONObject().put("id", id).put("version", version).put("codename", codename).put("label", label).put("reportedVersion", reportedVersion)

    companion object {
        private val value = Regex("[a-z0-9][a-z0-9.-]{0,31}")

        fun exactVersion(text: String): String? =
            text.trim().takeIf { it.firstOrNull()?.isDigit() == true && value.matches(it) }

        fun decode(record: JSONObject?): GuestRelease? = record?.let {
            val id = it.optString("id")
            if (!value.matches(id)) return null
            GuestRelease(id, it.optString("version").takeIf(value::matches).orEmpty(),
                it.optString("codename").takeIf(value::matches).orEmpty(), it.optString("label").take(90), exactVersion(it.optString("reportedVersion")))
        }

        fun parse(text: String): GuestRelease? {
            val fields = text.lineSequence().map { it.split('=', limit = 2) }.filter { it.size == 2 }
                .associate { it[0] to it[1].trim().removeSurrounding("\"").removeSurrounding("'") }
            val id = fields["ID"]?.takeIf(value::matches) ?: return null
            val version = fields["VERSION_ID"]?.takeIf(value::matches).orEmpty()
            val code = fields["VERSION_CODENAME"]?.takeIf(value::matches).orEmpty()
            val label = (fields["PRETTY_NAME"] ?: fields["NAME"] ?: id).filterNot(Char::isISOControl).take(90)
            return GuestRelease(id, version, code, label)
        }

        fun read(root: File): GuestRelease? {
            val release = sequenceOf("etc/os-release", "usr/lib/os-release").firstNotNullOfOrNull {
                readReleaseFile(root, it)?.let(::parse)
            } ?: return null
            val version = readReleaseFile(root, "etc/lsb-release")?.lineSequence()
                ?.firstOrNull { it.startsWith("DISTRIB_RELEASE=") }?.substringAfter('=')
                ?.trim()?.removeSurrounding("\"")?.removeSurrounding("'")?.let(::exactVersion)
            return release.copy(reportedVersion = version)
        }

        private fun readReleaseFile(root: File, relative: String): String? {
            val parts = relative.split('/')
            var current = root.toPath()
            for (part in parts.dropLast(1)) {
                current = current.resolve(part)
                if (!Files.isDirectory(current, NOFOLLOW_LINKS)) return null
            }
            val file = current.resolve(parts.last())
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
            return runCatching {
                Files.newByteChannel(file, setOf(READ, NOFOLLOW_LINKS)).use { channel ->
                    val bytes = Channels.newInputStream(channel).readNBytes(8192)
                    if (bytes.size == 8192) null else bytes.decodeToString()
                }
            }.getOrNull()
        }
    }
}
