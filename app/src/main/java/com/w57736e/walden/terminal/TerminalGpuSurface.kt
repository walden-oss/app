package com.w57736e.walden.terminal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.view.Surface
import android.view.TextureView
import androidx.annotation.Keep
import kotlin.math.ceil

/** A texture stays in the View hierarchy so the terminal follows scroll, resize and navigation. */
internal class TerminalGpuSurface(context: Context, private val repaint: () -> Unit) :
    TextureView(context), TextureView.SurfaceTextureListener {
    private val font = TerminalGlyphRasterizer()
    private val viewport = FloatArray(9)
    private var waitingForTexture = true
    var renderer = 0L
        private set
    var generation = 0
        private set
    private var configuredFont: TerminalFont? = null

    init {
        isOpaque = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        surfaceTextureListener = this
    }

    fun setFont(face: Typeface, size: Float, width: Float, height: Float, baseline: Float) {
        val next = TerminalFont(face, size, width, height, baseline)
        if (next == configuredFont) return
        configuredFont = next
        font.configure(++generation, next)
    }

    fun drawStatus(): Int {
        if (renderer == 0L) return if (isAvailable) -1 else 0
        val ready = readyAt(renderer)
        if (ready < 0L) return -1
        // TextureView dispatches its listener before RenderThread acquires the buffer. Read the
        // live timestamp on the next draw so a single frame suffices to uncover the terminal.
        if (waitingForTexture && ready > 0L && (surfaceTexture?.timestamp ?: 0L) >= ready)
            waitingForTexture = false
        return if (waitingForTexture) 0 else 1
    }

    fun draw(terminal: TerminalBuffer, offset: Int, header: IntArray, width: Int, height: Int, face: Typeface,
             size: Float, left: Float, top: Float, right: Float, bottom: Float, cellWidth: Float,
             rowHeight: Float, baseline: Float, radius: Float, stroke: Float, focus: Int, cursor: Boolean, ring: Boolean,
             selection: VisibleTerminalSelection?, selectionColor: Int) {
        if (renderer == 0L) return
        setFont(face, size, cellWidth, rowHeight, baseline)
        viewport[0] = left
        viewport[1] = top
        viewport[2] = right
        viewport[3] = bottom
        viewport[4] = cellWidth
        viewport[5] = rowHeight
        viewport[6] = baseline
        viewport[7] = radius
        viewport[8] = stroke
        terminal.publish(renderer, offset, header, viewport, width, height, focus, generation, cursor, ring, selection, selectionColor)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        waitingForTexture = true
        val surface = Surface(texture)
        try {
            renderer = attach(surface, font, width, height)
        } finally {
            surface.release()
        }
        repaint()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        waitingForTexture = true
        if (renderer != 0L) resize(renderer, width, height)
        repaint()
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        val handle = renderer
        renderer = 0
        if (handle != 0L) detach(handle)
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (waitingForTexture) repaint()
    }

    private external fun attach(surface: Surface, rasterizer: TerminalGlyphRasterizer, width: Int, height: Int): Long
    private external fun resize(renderer: Long, width: Int, height: Int)
    private external fun readyAt(renderer: Long): Long
    private external fun detach(renderer: Long)
}

internal data class TerminalFont(val typeface: Typeface, val textSize: Float, val width: Float,
    val height: Float, val baseline: Float)

/** Android shapes only atlas misses, preserving the configured font and CJK fallback chain. */
@Keep
internal class TerminalGlyphRasterizer {
    @Volatile private var configured: Pair<Int, TerminalFont>? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { color = Color.WHITE }
    private val text = StringBuilder(8)

    fun configure(generation: Int, font: TerminalFont) { configured = generation to font }

    @Keep
    fun rasterize(generation: Int, style: Int, cells: Int, a: Int, b: Int, c: Int, d: Int, e: Int, f: Int): Bitmap? {
        val (current, font) = configured ?: return null
        if (current != generation) return null
        text.setLength(0)
        val codepoints = intArrayOf(a, b, c, d, e, f)
        for (cp in codepoints) {
            if (cp <= 0 || !Character.isValidCodePoint(cp)) break
            text.appendCodePoint(cp)
        }
        if (text.isEmpty()) return null
        paint.typeface = font.typeface
        paint.textSize = font.textSize
        paint.isFakeBoldText = style and 1 != 0
        paint.textSkewX = if (style and 4 != 0) -.2f else 0f
        paint.textScaleX = 1f
        val width = font.width * cells
        val advance = paint.measureText(text, 0, text.length)
        if (advance > width) paint.textScaleX = width / advance
        val x = if (cells == 2) ((width - advance) / 2).coerceAtLeast(0f) else 0f
        return Bitmap.createBitmap(ceil(width).toInt(), ceil(font.height).toInt(), Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawText(text, 0, text.length, x, font.baseline, paint)
        }
    }
}
