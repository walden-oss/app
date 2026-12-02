package com.w57736e.walden.bridge

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import org.json.JSONObject

internal class AndroidClipboard(context: Context) {
    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    @Synchronized
    fun readSince(previous: Long): JSONObject {
        val description = clipboard.primaryClipDescription ?: return JSONObject()
        val stamp = description.timestamp
        val result = JSONObject().put("revision", stamp)
        if (stamp == previous || description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true ||
            !description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)) return result
        val clip = clipboard.primaryClip ?: return result
        if (clip.description.timestamp != stamp || clip.itemCount != 1 ||
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true) return result
        val text = clip.getItemAt(0).text?.toString() ?: return result
        if ('\u0000' !in text && text.toByteArray().size <= LIMIT) result.put("text", text)
        return result
    }

    @Synchronized
    fun set(data: ByteArray) {
        require(data.isNotEmpty() && data.size <= LIMIT) { "Clipboard text exceeds 256 KiB or is empty" }
        val text = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(data)).toString()
        require('\u0000' !in text) { "Only clipboard text is supported" }
        clipboard.setPrimaryClip(ClipData.newPlainText("Wayland Workspace", text))
    }

    companion object { const val LIMIT = 256 * 1024 }
}
