package com.w57736e.walden.display

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.RectF
import com.caverock.androidsvg.SVG
import kotlin.math.roundToInt

private const val iconPixels = 96

internal fun decodeWorkspaceIcon(bytes: ByteArray): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return if (bounds.outMimeType == "image/png") {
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
}
