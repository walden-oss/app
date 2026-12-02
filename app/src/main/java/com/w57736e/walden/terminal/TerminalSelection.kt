package com.w57736e.walden.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import com.w57736e.walden.R
import com.w57736e.walden.tr
import kotlin.math.roundToInt

internal const val terminalMaxRows = 512

internal data class TerminalCell(val row: Int, val column: Int) : Comparable<TerminalCell> {
    override fun compareTo(other: TerminalCell): Int =
        if (row == other.row) column.compareTo(other.column) else row.compareTo(other.row)
}

internal data class TerminalRange(val start: TerminalCell, val end: TerminalCell) {
    fun extend(span: TerminalRange) = TerminalRange(minOf(start, span.start), maxOf(end, span.end))
}

internal data class SelectionViewport(
    val left: Float, val top: Float, val cellWidth: Float, val rowHeight: Float,
    val columns: Int, val rows: Int, val firstRow: Int, val oldest: Int, val newest: Int,
    val alternate: Boolean, val bottom: Float,
) {
    val right get() = left + columns * cellWidth
    val gridBottom get() = top + rows * rowHeight

    fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < minOf(bottom, gridBottom)

    fun cell(x: Float, y: Float) = TerminalCell(
        firstRow + ((y - top) / rowHeight).toInt().coerceIn(0, rows - 1),
        ((x - left) / cellWidth).toInt().coerceIn(0, columns - 1),
    )

    fun visible(range: TerminalRange): VisibleTerminalSelection? {
        val count = rows * columns
        fun position(cell: TerminalCell) =
            ((cell.row.toLong() - firstRow) * columns + cell.column).coerceIn(0, count.toLong()).toInt()
        val first = position(range.start)
        val end = position(range.end)
        return if (first < end) VisibleTerminalSelection(first, end) else null
    }
}

internal data class VisibleTerminalSelection(val first: Int, val end: Int)

internal class TerminalSelection(
    private val host: View,
    private val terminal: TerminalBuffer,
    private val viewport: () -> SelectionViewport,
    private val scroll: (Int) -> Boolean,
    private val paste: (CharSequence) -> Unit,
) {
    private data class Drag(val anchor: TerminalRange, val dx: Float = 0f, val dy: Float = 0f)
    private data class Handle(val start: Boolean, val bounds: Rect)

    private var range: TerminalRange? = null
    private var alternate = false
    private var drag: Drag? = null
    private var mode: ActionMode? = null
    private var link: Uri? = null
    private var lastViewport: SelectionViewport? = null
    private var lastDragCell: TerminalCell? = null
    private var fingerX = 0f
    private var fingerY = 0f
    private var edge = 0
    private var edgePosted = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = host.resources.displayMetrics.density
    private val hitRadius = 20f * density
    private val drawables by lazy {
        host.context.obtainStyledAttributes(null,
            intArrayOf(android.R.attr.textSelectHandleLeft, android.R.attr.textSelectHandleRight),
            android.R.attr.textViewStyle, 0).let { attributes ->
            try { arrayOf(attributes.getDrawable(0)?.mutate(), attributes.getDrawable(1)?.mutate()) }
            finally { attributes.recycle() }
        }
    }
    private val edgeScroll = object : Runnable {
        override fun run() {
            edgePosted = false
            if (drag != null && edge != 0 && scroll(edge)) {
                updateDrag(fingerX, fingerY)
                scheduleEdge()
            }
        }
    }
    val active get() = range != null
    val dragging get() = drag != null

    fun start(x: Float, y: Float, word: Boolean, hyperlink: Uri? = null): Boolean {
        val grid = viewport()
        if (!grid.contains(x, y)) return false
        val span = terminal.spanAt(grid.cell(x, y), grid.alternate, word) ?: return false
        clear()
        range = span
        alternate = grid.alternate
        link = hyperlink
        drag = Drag(span)
        host.invalidate()
        if (word) showMenu()
        return true
    }

    fun grabHandle(x: Float, y: Float): Boolean {
        val selected = range ?: return false
        val grid = viewport()
        val handle = listOfNotNull(handle(grid, selected.start, true), handle(grid, selected.end, false))
            .minByOrNull { squaredDistance(x, y, it.bounds.exactCenterX(), it.bounds.exactCenterY()) } ?: return false
        if (squaredDistance(x, y, handle.bounds.exactCenterX(), handle.bounds.exactCenterY()) > hitRadius * hitRadius) return false
        val boundary = if (handle.start) selected.start else selected.end
        val fixed = if (handle.start) selected.end else selected.start
        val targetColumn = boundary.column + if (handle.start) .5f else -.5f
        drag = Drag(TerminalRange(fixed, fixed), grid.left + targetColumn * grid.cellWidth - x,
            grid.top + (boundary.row - grid.firstRow + .5f) * grid.rowHeight - y)
        mode?.hide(3000)
        return true
    }

    fun move(x: Float, y: Float) {
        if (drag == null) return
        fingerX = x
        fingerY = y
        val grid = viewport()
        val margin = minOf(grid.rowHeight * 2, 18f * density)
        edge = when {
            y < grid.top + margin -> 1
            y > minOf(grid.bottom, grid.gridBottom) - margin -> -1
            else -> 0
        }
        updateDrag(x, y)
        scheduleEdge()
    }

    private fun updateDrag(x: Float, y: Float) {
        val moving = drag ?: return
        val grid = viewport()
        val point = grid.cell(x + moving.dx, y + moving.dy)
        if (point == lastDragCell) return
        val span = terminal.spanAt(point, alternate, false) ?: return
        lastDragCell = point
        val next = moving.anchor.extend(span)
        if (next == range) return
        range = next
        if (link != null) {
            link = null
            mode?.invalidate()
        }
        mode?.hide(3000)
        host.invalidate()
    }

    private fun scheduleEdge() {
        if (edge != 0 && !edgePosted) {
            edgePosted = true
            host.postDelayed(edgeScroll, 65)
        }
    }

    private fun stopDrag() {
        drag = null
        lastDragCell = null
        edge = 0
        edgePosted = false
        host.removeCallbacks(edgeScroll)
    }

    fun release() {
        stopDrag()
        showMenu()
        mode?.hide(0)
        mode?.invalidateContentRect()
    }

    fun clear() {
        if (range == null && mode == null && drag == null) return
        stopDrag()
        range = null
        link = null
        lastViewport = null
        val previous = mode
        mode = null
        previous?.finish()
        host.invalidate()
    }

    fun visible(): VisibleTerminalSelection? {
        val selected = range ?: return null
        val grid = viewport()
        if (grid.alternate != alternate || selected.start.row < grid.oldest || selected.end.row > grid.newest ||
            selected.end.column > grid.columns) {
            host.post { if (range == selected) clear() }
            return null
        }
        if (grid != lastViewport) {
            lastViewport = grid
            mode?.invalidateContentRect()
        }
        return grid.visible(selected)
    }

    fun drawHighlight(canvas: Canvas, visible: VisibleTerminalSelection, color: Int) {
        val grid = viewport()
        paint.color = color
        val last = (visible.end - 1) / grid.columns
        canvas.save()
        canvas.clipRect(grid.left, grid.top, grid.right, grid.bottom)
        for (row in visible.first / grid.columns..last) {
            val first = maxOf(0, visible.first - row * grid.columns)
            val end = minOf(grid.columns, visible.end - row * grid.columns)
            val top = grid.top + row * grid.rowHeight
            canvas.drawRect(grid.left + first * grid.cellWidth, top,
                grid.left + end * grid.cellWidth, top + grid.rowHeight, paint)
        }
        canvas.restore()
    }

    fun drawHandles(canvas: Canvas, color: Int) {
        val selected = range ?: return
        val grid = viewport()
        drawHandle(canvas, handle(grid, selected.start, true), color)
        drawHandle(canvas, handle(grid, selected.end, false), color)
    }

    private fun handle(grid: SelectionViewport, point: TerminalCell, start: Boolean): Handle? {
        val row = point.row - grid.firstRow
        if (row !in 0 until grid.rows) return null
        val x = grid.left + point.column * grid.cellWidth
        val y = grid.top + (row + 1) * grid.rowHeight
        val drawable = drawables[if (start) 0 else 1]
        val height = (drawable?.intrinsicHeight?.takeIf { it > 0 } ?: (20 * density).roundToInt())
            .coerceAtMost(grid.bottom.toInt().coerceAtLeast(1))
        val width = (drawable?.intrinsicWidth?.takeIf { it > 0 } ?: (20 * density).roundToInt())
            .coerceAtMost(host.width.coerceAtLeast(1))
        val left = (x - width * if (start) .75f else .25f).roundToInt().coerceIn(0, (host.width - width).coerceAtLeast(0))
        val top = minOf(y.roundToInt(), grid.bottom.toInt() - height)
        return Handle(start, Rect(left, top, left + width, top + height))
    }

    private fun drawHandle(canvas: Canvas, handle: Handle?, color: Int) {
        if (handle == null) return
        val drawable = drawables[if (handle.start) 0 else 1]
        val bounds = handle.bounds
        if (drawable != null) {
            drawable.setTint(color)
            drawable.bounds = bounds
            drawable.draw(canvas)
        } else {
            paint.color = color
            val radius = minOf(bounds.width(), bounds.height()) * .42f
            val x = bounds.exactCenterX()
            val y = bounds.exactCenterY()
            canvas.drawCircle(x, y, radius, paint)
            canvas.drawRect(if (handle.start) x else x - radius, y - radius,
                if (handle.start) x + radius else x, y, paint)
        }
    }

    private fun showMenu() {
        if (range != null && mode == null) mode = host.startActionMode(actions, ActionMode.TYPE_FLOATING)
    }

    private val actions = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.add(Menu.NONE, android.R.id.copy, 0, android.R.string.copy)
            val clipboard = host.context.getSystemService(ClipboardManager::class.java)
            if (terminal.interactive && clipboard?.primaryClipDescription?.hasMimeType("text/*") == true)
                menu.add(Menu.NONE, android.R.id.paste, 1, android.R.string.paste)
            menu.add(Menu.NONE, shareItem, 2, tr(R.string.terminal_selection_share))
            if (link != null) menu.add(Menu.NONE, linkItem, 3, tr(R.string.terminal_selection_open_link))
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val linkAction = menu.findItem(linkItem) ?: return false
            val visible = link != null
            if (linkAction.isVisible == visible) return false
            linkAction.isVisible = visible
            return true
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            val grid = viewport()
            val selected = range
            val visible = selected?.let(grid::visible)
            if (selected == null || visible == null) {
                outRect.setEmpty()
                return
            }
            val first = visible.first / grid.columns
            val last = (visible.end - 1) / grid.columns
            val left = if (first == last) visible.first % grid.columns else 0
            val right = if (first == last) (visible.end - 1) % grid.columns + 1 else grid.columns
            val bottom = maxOf((grid.top + (last + 1) * grid.rowHeight).roundToInt(),
                handle(grid, selected.start, true)?.bounds?.bottom ?: 0,
                handle(grid, selected.end, false)?.bounds?.bottom ?: 0)
            outRect.set((grid.left + left * grid.cellWidth).roundToInt(), (grid.top + first * grid.rowHeight).roundToInt(),
                (grid.left + right * grid.cellWidth).roundToInt(), bottom)
            val clip = Rect()
            if (!view.getLocalVisibleRect(clip) || !outRect.intersect(clip)) outRect.setEmpty()
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val context = host.context
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            when (item.itemId) {
                android.R.id.paste -> clipboard?.primaryClip?.let { clip ->
                    if (clip.itemCount > 0) clip.getItemAt(0).text?.let(paste)
                }
                android.R.id.copy, shareItem -> {
                    val text = range?.let { terminal.selectedText(it, alternate) }
                    if (text == null) Toast.makeText(context, tr(R.string.terminal_selection_unavailable), Toast.LENGTH_SHORT).show()
                    else if (item.itemId == android.R.id.copy) clipboard?.setPrimaryClip(ClipData.newPlainText("", text))
                    else {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                        runCatching { context.startActivity(Intent.createChooser(send, null)) }
                    }
                }
                linkItem -> link?.let { uri ->
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
                }
                else -> return false
            }
            mode.finish()
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            if (this@TerminalSelection.mode === mode) {
                this@TerminalSelection.mode = null
                clear()
            }
        }
    }

    private companion object {
        const val shareItem = 1
        const val linkItem = 2
        fun squaredDistance(x: Float, y: Float, otherX: Float, otherY: Float): Float {
            val dx = x - otherX
            val dy = y - otherY
            return dx * dx + dy * dy
        }
    }
}
