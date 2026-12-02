package com.w57736e.walden.terminal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Typeface
import android.util.LruCache
import kotlin.math.sin

/** Records rows at their current pixel size. A PTY write only invalidates changed rows. */
internal class TerminalCanvas {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyph = StringBuilder(8)
    private val clip = Path()
    private val bounds = RectF()
    private val header = IntArray(TerminalBuffer.header)
    private var cells = IntArray(0)
    private var damage = IntArray(0)
    private var rowNodes = emptyArray<Row>()
    private var resetRows = true
    private var columns = 0
    private var width = 0
    private var height = 0
    private var left = 0f
    private var cellWidth = 0f
    private var lineHeight = 0f
    private var baseline = 0f
    private var defaultInk = 0
    private var defaultPaper = 0
    private var graphics: CanvasImages? = null

    private class Row {
        val background = RenderNode("Terminal background")
        val text = RenderNode("Terminal text")
        var dirty = true
    }

    fun draw(canvas: Canvas, terminal: TerminalBuffer, offset: Int, hint: IntArray, font: Paint, width: Int, height: Int,
             left: Float, top: Float, right: Float, bottom: Float, cellWidth: Float, lineHeight: Float,
             baseline: Float, radius: Float, stroke: Float, focus: Int, showCursor: Boolean, showRing: Boolean) {
        val count = hint[3]
        val columns = hint[4]
        if (count <= 0 || columns <= 0 || width <= 0 || height <= 0) return
        if (columns != this.columns || damage.size != count) {
            this.columns = columns
            damage = IntArray(count)
            cells = IntArray(count * columns * TerminalBuffer.fields)
            rowNodes = if (canvas.isHardwareAccelerated) Array(count) { Row() } else emptyArray()
            resetRows = true
        }
        if (!terminal.canvasRows(offset, header, cells, damage, resetRows)) {
            if (resetRows) return
            damage.fill(0)
        }
        resetRows = false
        val nextTypeface = font.typeface ?: Typeface.MONOSPACE
        if (width != this.width || height != this.height || left != this.left ||
            cellWidth != this.cellWidth || lineHeight != this.lineHeight || baseline != this.baseline ||
            defaultInk != header[7] || defaultPaper != header[8] || ink.typeface != nextTypeface ||
            ink.textSize != font.textSize) rowNodes.forEach { it.dirty = true }
        this.width = width
        this.height = height
        this.left = left
        this.cellWidth = cellWidth
        this.lineHeight = lineHeight
        this.baseline = baseline
        defaultInk = header[7]
        defaultPaper = header[8]
        ink.typeface = nextTypeface
        ink.textSize = font.textSize

        bounds.set(0f, 0f, width.toFloat(), height.toFloat())
        fill.style = Paint.Style.FILL
        fill.color = defaultPaper
        canvas.drawRoundRect(bounds, radius, radius, fill)
        canvas.save()
        if (radius != 0f) {
            clip.rewind()
            clip.addRoundRect(bounds, radius, radius, Path.Direction.CW)
            canvas.clipPath(clip)
        }
        if (header[10] != 0) margins(canvas, count, top)
        canvas.clipRect(left, top, right, bottom)
        canvas.translate(0f, top)

        val images = if (header[TerminalBuffer.imageCount] == 0) null else {
            (graphics ?: CanvasImages().also { graphics = it }).apply {
                update(terminal, offset, header[TerminalBuffer.imageCount], cellWidth, lineHeight)
            }
        }
        if (images == null) graphics = null
        images?.draw(canvas, terminal, offset, left, -1)
        if (canvas.isHardwareAccelerated && rowNodes.size != count) rowNodes = Array(count) { Row() }
        val record = canvas.isHardwareAccelerated
        val rowPixels = lineHeight.toInt().coerceAtLeast(1)
        if (record) {
            for (row in 0 until count) {
                val node = rowNodes[row]
                if (!node.dirty && damage[row] == 0) continue
                node.background.setPosition(0, 0, width, rowPixels)
                node.text.setPosition(0, 0, width, rowPixels)
                rowBackground(node.background.beginRecording(), row)
                node.background.endRecording()
                rowInk(node.text.beginRecording(), row, stroke)
                node.text.endRecording()
                node.dirty = false
            }
        }
        for (row in 0 until count) {
            canvas.save()
            canvas.translate(0f, row * lineHeight)
            if (record) canvas.drawRenderNode(rowNodes[row].background) else rowBackground(canvas, row)
            canvas.restore()
        }
        images?.draw(canvas, terminal, offset, left, 0)
        for (row in 0 until count) {
            canvas.save()
            canvas.translate(0f, row * lineHeight)
            if (record) canvas.drawRenderNode(rowNodes[row].text) else rowInk(canvas, row, stroke)
            canvas.restore()
        }
        if (showCursor && header[0] in 0 until count && header[1] in 0 until columns)
            drawCursor(canvas, header[0], header[1], stroke)
        images?.draw(canvas, terminal, offset, left, 1)
        canvas.restore()
        if (showRing) {
            fill.color = focus
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = stroke
            bounds.inset(stroke / 2, stroke / 2)
            canvas.drawRoundRect(bounds, radius, radius, fill)
            fill.style = Paint.Style.FILL
        }
    }

    private fun color(value: Int) = when (value) {
        0 -> defaultPaper
        1 -> defaultInk
        else -> value
    }

    private fun index(row: Int, col: Int) = (row * columns + col) * TerminalBuffer.fields
    private fun continuation(i: Int, col: Int) =
        col > 0 && cells[i] == -1 && cells[i - TerminalBuffer.fields + 9] > 1
    private fun span(i: Int) = cellWidth * cells[i + 9].coerceIn(1, 2)

    private fun margins(canvas: Canvas, count: Int, top: Float) {
        fun background(row: Int, col: Int): Int {
            val i = index(row, col)
            return color(cells[(if (continuation(i, col)) i - TerminalBuffer.fields else i) + 7])
        }
        val endX = left + columns * cellWidth
        for (row in 0 until count) {
            val y = top + row * lineHeight
            fill.color = background(row, 0)
            canvas.drawRect(0f, y, left, y + lineHeight, fill)
            fill.color = background(row, columns - 1)
            canvas.drawRect(endX, y, width.toFloat(), y + lineHeight, fill)
        }
        val endY = top + count * lineHeight
        for (col in 0 until columns) {
            val x = if (col == 0) 0f else left + col * cellWidth
            val end = if (col == columns - 1) width.toFloat() else left + (col + 1) * cellWidth
            fill.color = background(0, col)
            canvas.drawRect(x, 0f, end, top, fill)
            fill.color = background(count - 1, col)
            canvas.drawRect(x, endY, end, height.toFloat(), fill)
        }
    }

    private fun rowBackground(canvas: Canvas, row: Int) {
        for (col in 0 until columns) {
            val i = index(row, col)
            if (continuation(i, col)) continue
            fill.color = color(cells[i + 7])
            if (fill.color != defaultPaper) {
                val x = left + col * cellWidth
                canvas.drawRect(x, 0f, x + span(i), lineHeight, fill)
            }
        }
    }

    private fun rowInk(canvas: Canvas, row: Int, stroke: Float) {
        for (col in 0 until columns) {
            val i = index(row, col)
            if (!continuation(i, col)) drawInk(canvas, i, left + col * cellWidth, color(cells[i + 6]), stroke)
        }
    }

    private fun drawInk(canvas: Canvas, i: Int, x: Float, foreground: Int, stroke: Float) {
        val flags = cells[i + 8]
        if (flags and 16 != 0) return
        val span = span(i)
        if (cells[i] > 32) {
            glyph.setLength(0)
            for (index in i until i + 6) {
                val cp = cells[index]
                if (cp <= 0 || !Character.isValidCodePoint(cp)) break
                glyph.appendCodePoint(cp)
            }
            ink.color = foreground
            ink.isFakeBoldText = flags and 1 != 0
            ink.textSkewX = if (flags and 4 != 0) -.2f else 0f
            ink.isStrikeThruText = flags and 8 != 0
            val advance = if (cells[i + 9] > 1) ink.measureText(glyph, 0, glyph.length) else span
            ink.textScaleX = if (advance > span) span / advance else 1f
            canvas.drawText(glyph, 0, glyph.length, x + ((span - advance) / 2).coerceAtLeast(0f), baseline, ink)
            ink.textScaleX = 1f
        }
        val style = flags shr 5 and 7
        if (style == 0 && cells[i + 11] == 0) return
        fill.color = cells[i + 10].takeUnless { it == 0 || it == 1 } ?: foreground
        val thickness = (stroke * .5f).coerceAtLeast(1f)
        val line = lineHeight - 2.5f * thickness
        if (style <= 2) {
            canvas.drawRect(x, line, x + span, line + thickness, fill)
            if (style == 2) canvas.drawRect(x, line + 1.5f * thickness, x + span, line + 2.5f * thickness, fill)
        } else {
            val step = if (style == 4) 3 * thickness else if (style == 5) 7 * thickness else 1f
            val length = if (style == 5) 4 * thickness else thickness
            var dx = 0f
            while (dx < span) {
                val dy = if (style == 3) sin((x + dx) * 1.6f / thickness) * thickness else 0f
                canvas.drawRect(x + dx, line + dy, x + minOf(span, dx + length), line + dy + thickness, fill)
                dx += step
            }
        }
    }

    private fun drawCursor(canvas: Canvas, row: Int, rawColumn: Int, stroke: Float) {
        val column = if (continuation(index(row, rawColumn), rawColumn)) rawColumn - 1 else rawColumn
        val i = index(row, column)
        val x = left + column * cellWidth
        val span = span(i)
        canvas.save()
        canvas.translate(0f, row * lineHeight)
        fill.color = header[9]
        when (header[5]) {
            1 -> {
                canvas.drawRect(x, 0f, x + span, lineHeight, fill)
                drawInk(canvas, i, x, color(cells[i + 7]), stroke)
            }
            2 -> canvas.drawRect(x, lineHeight - stroke, x + span, lineHeight, fill)
            else -> canvas.drawRect(x, 0f, x + stroke, lineHeight, fill)
        }
        canvas.restore()
    }
}

private class CanvasImages {
    private val cache = object : LruCache<Int, Bitmap>(64 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount
    }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val source = Rect()
    private val destination = RectF()
    private var placements = IntArray(0)
    private var count = 0

    fun update(terminal: TerminalBuffer, offset: Int, expected: Int, width: Float, height: Float) {
        if (placements.size < expected * Fields) placements = placements.copyOf(expected * Fields)
        val updated = terminal.images(offset, width, height, placements)
        if (updated >= 0) count = updated
    }

    fun draw(canvas: Canvas, terminal: TerminalBuffer, offset: Int, left: Float, layer: Int) {
        for (i in 0 until count * Fields step Fields) {
            if (placements[i + 3] != layer) continue
            val version = placements[i]
            val bitmap = cache[version] ?: Bitmap.createBitmap(placements[i + 1], placements[i + 2], Bitmap.Config.ARGB_8888).also {
                if (terminal.bitmap(offset, version, it)) cache.put(version, it) else it.recycle()
            }
            if (bitmap.isRecycled) continue
            source.set(placements[i + 4], placements[i + 5], placements[i + 4] + placements[i + 6],
                placements[i + 5] + placements[i + 7])
            val x = left + placements[i + 8]
            val y = placements[i + 9].toFloat()
            destination.set(x, y, x + placements[i + 10], y + placements[i + 11])
            canvas.drawBitmap(bitmap, source, destination, paint)
        }
    }

    companion object { private const val Fields = 12 }
}
