package com.w57736e.walden.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

import com.w57736e.walden.display.decodeWorkspaceIcon

private const val maxIconBytes = 512 * 1024

private fun iconFile(context: Context) = AtomicFile(File(context.filesDir, "desktop-handle.png"))

internal suspend fun importDesktopIcon(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readNBytes(maxIconBytes + 1) }
    require(bytes.isNotEmpty() && bytes.size <= maxIconBytes)
    val icon = decodeWorkspaceIcon(bytes)
    val target = iconFile(context)
    val output = target.startWrite()
    try {
        check(icon.compress(Bitmap.CompressFormat.PNG, 100, output))
        target.finishWrite(output)
    } catch (error: Exception) {
        target.failWrite(output)
        throw error
    }
    UUID.randomUUID().toString()
}

@Composable
internal fun rememberDesktopIcon(revision: String): ImageBitmap? {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, context, revision) {
        value = if (revision.isBlank()) null else withContext(Dispatchers.IO) {
            runCatching { iconFile(context).openRead().use { BitmapFactory.decodeStream(it)?.asImageBitmap() } }.getOrNull()
        }
    }
    return icon
}
