package com.w57736e.walden.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.RectF
import android.net.Uri
import android.util.AtomicFile
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

private const val iconPixels = 96
private const val maxIconBytes = 512 * 1024

private fun iconFile(context: Context) = AtomicFile(File(context.filesDir, "desktop-handle.png"))

internal suspend fun importDesktopIcon(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readNBytes(maxIconBytes + 1) }
    require(bytes.isNotEmpty() && bytes.size <= maxIconBytes)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val icon = if (bounds.outMimeType == "image/png") {
        require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = Integer.highestOneBit((longest / (iconPixels * 2)).coerceAtLeast(1))
        }))
        val scale = iconPixels.toFloat() / maxOf(decoded.width, decoded.height)
        Bitmap.createScaledBitmap(decoded, (decoded.width * scale).roundToInt().coerceAtLeast(1),
            (decoded.height * scale).roundToInt().coerceAtLeast(1), true)
    } else {
        val xml = bytes.decodeToString(throwOnInvalidSequence = true)
        require(!xml.contains("<!DOCTYPE", ignoreCase = true) && !xml.contains("<!ENTITY", ignoreCase = true) && '\u0000' !in xml)
        Bitmap.createBitmap(iconPixels, iconPixels, Bitmap.Config.ARGB_8888).also { bitmap ->
            SVG.getFromString(xml).renderToCanvas(Canvas(bitmap), RectF(0f, 0f, iconPixels.toFloat(), iconPixels.toFloat()))
        }
    }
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
