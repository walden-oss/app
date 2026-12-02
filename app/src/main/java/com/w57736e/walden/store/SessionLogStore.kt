package com.w57736e.walden.store

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal data class SessionLogEntry(val time: Long, val distribution: String, val text: String, val distributionId: String? = null)

internal class SessionLogStore(files: File) {
    private val sessionLog = AtomicFile(File(files, "last-session.log"))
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

    companion object {
        const val logLimit = 120_000
        private const val logCount = 12
    }
}
