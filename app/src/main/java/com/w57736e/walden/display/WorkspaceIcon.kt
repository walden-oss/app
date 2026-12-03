package com.w57736e.walden.display

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.caverock.androidsvg.SVG

private const val iconPixels = 96

private fun fittedBounds(width: Float, height: Float): RectF {
    val scale = iconPixels / maxOf(width, height)
    val left = (iconPixels - width * scale) / 2
    val top = (iconPixels - height * scale) / 2
    return RectF(left, top, iconPixels - left, iconPixels - top)
}

internal fun decodeWorkspaceIcon(bytes: ByteArray): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return if (bounds.outMimeType == "image/png") {
        require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = Integer.highestOneBit((longest / (iconPixels * 2)).coerceAtLeast(1))
        }))
        if (decoded.width == iconPixels && decoded.height == iconPixels) return decoded
        val target = fittedBounds(decoded.width.toFloat(), decoded.height.toFloat())
        Bitmap.createBitmap(iconPixels, iconPixels, Bitmap.Config.ARGB_8888).also { bitmap ->
            Canvas(bitmap).drawBitmap(decoded, null, target, Paint(Paint.FILTER_BITMAP_FLAG))
        }
    } else {
        val xml = bytes.decodeToString(throwOnInvalidSequence = true)
        require(!xml.contains("<!DOCTYPE", ignoreCase = true) && !xml.contains("<!ENTITY", ignoreCase = true) && '\u0000' !in xml)
        val svg = SVG.getFromString(xml)
        val viewBox = svg.documentViewBox
        val width = svg.documentWidth.takeIf { it > 0f } ?: viewBox?.width() ?: iconPixels.toFloat()
        val height = svg.documentHeight.takeIf { it > 0f } ?: viewBox?.height() ?: iconPixels.toFloat()
        require(width.isFinite() && height.isFinite() && width > 0f && height > 0f)
        if (viewBox == null) svg.setDocumentViewBox(0f, 0f, width, height)
        val target = fittedBounds(width, height)
        svg.setDocumentWidth(target.width())
        svg.setDocumentHeight(target.height())
        Bitmap.createBitmap(iconPixels, iconPixels, Bitmap.Config.ARGB_8888).also { bitmap ->
            svg.renderToCanvas(Canvas(bitmap), target)
        }
    }
}
