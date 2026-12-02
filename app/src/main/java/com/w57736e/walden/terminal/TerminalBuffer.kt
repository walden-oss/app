package com.w57736e.walden.terminal

import android.view.KeyEvent
import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import com.w57736e.walden.model.TerminalPalette
import java.io.Closeable
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Owns one VT screen and its keyboard encoder for an interactive shell. */
internal class TerminalBuffer(
    readOnly: Boolean = false,
    private val onResize: (Int, Int) -> Unit = { _, _ -> },
    private val send: (ByteArray) -> Unit,
) : Closeable {
    private val mutex = ReentrantLock()
    private var handle = create()
    val revision = MutableStateFlow(0)
    val progress = MutableStateFlow(0)
    val background = MutableStateFlow(0)
    @Volatile private var clipboardPending = false
    @Volatile var interactive = !readOnly
        private set

    fun feed(bytes: ByteArray, length: Int, offset: Int = 0): Unit = mutex.withLock {
        if (handle == 0L) return
        transmit(feedBytes(handle, bytes, offset, length))
        val changes = feedState(handle)
        progress.value = changes and 0xfff
        clipboardPending = changes and 0x1000 != 0
        if (trackBackground) background.value = resolveViewportBackground(handle, true)
        revision.value++
    }

    private var columns = initialColumns
    private var rows = initialRows
    private var palette = TerminalPalette.Classic
    private var transcript: String? = null
    private var trackBackground = false

    fun loadTranscript(log: String): Unit = mutex.withLock {
        val previous = transcript.orEmpty()
        if (transcript == log) return
        transcript = log
        if (previous.isEmpty() || log.startsWith(previous)) {
            val suffix = log.substring(previous.length)
            if (suffix.isNotEmpty()) replay(suffix, previous.endsWith('\r'))
        } else {
            val anchor = previous.takeLast(256)
            val overlap = log.lastIndexOf(anchor).takeIf { it >= 0 }?.plus(anchor.length)
                ?.takeIf { previous.endsWith(log.substring(0, it)) }
            if (overlap != null && overlap >= 256) replay(log.substring(overlap), previous.endsWith('\r'))
            else reset(columns, log)
        }
    }

    private fun replay(text: String, afterCarriageReturn: Boolean = false) {
        val body = if (afterCarriageReturn && text.startsWith('\n')) "\n" + normalize(text.drop(1)) else normalize(text)
        val bytes = body.encodeToByteArray()
        feed(bytes, bytes.size)
    }

    private fun normalize(text: String) = text.replace("\r\n", "\n").replace("\n", "\r\n")

    private fun reset(columns: Int, log: String) {
        if (handle == 0L) return
        destroy(handle)
        handle = create()
        applyPalette(handle, palette.colors().toIntArray())
        resizeScreen(handle, rows, columns)
        replay(log)
    }

    fun updatePalette(value: TerminalPalette): Unit = mutex.withLock {
        if (handle == 0L || value == palette) return
        palette = value
        applyPalette(handle, value.colors().toIntArray())
        if (trackBackground) background.value = resolveViewportBackground(handle, true)
        revision.value++
    }

    fun resize(rows: Int, columns: Int): Boolean = mutex.withLock {
        if (handle == 0L || this.columns == columns && this.rows == rows) return false
        this.columns = columns
        this.rows = rows
        val history = transcript
        if (history != null) reset(columns, history) else resizeScreen(handle, rows, columns)
        sendSize()
        revision.value++
        return true
    }

    fun sendSize() = mutex.withLock { onResize(rows, columns) }

    fun clearProgress() {
        if (progress.value == 0) return
        val reset = "\u001b]9;4;0;0\u0007".encodeToByteArray()
        feed(reset, reset.size)
    }

    fun snapshot(offset: Int, screen: IntArray) = tryReadFrame {
        render(it, offset, screen)
    }

    fun viewportBackground(inferFromAlternateScreen: Boolean = true): Int = mutex.withLock {
        if (handle == 0L) 0 else resolveViewportBackground(handle, inferFromAlternateScreen)
    }

    fun trackViewportBackground(track: Boolean): Unit = mutex.withLock {
        trackBackground = track
        if (track && handle != 0L) background.value = resolveViewportBackground(handle, true)
    }

    fun publish(renderer: Long, offset: Int, header: IntArray, geometry: FloatArray,
        width: Int, height: Int, focus: Int, generation: Int, cursor: Boolean, ring: Boolean,
        selection: VisibleTerminalSelection?, selectionColor: Int) = tryReadFrame {
        publishFrame(it, renderer, offset, header, geometry, width, height, focus, generation, cursor, ring,
            selection?.first ?: 0, selection?.end ?: 0, selectionColor, header[11], header[10])
    }

    fun canvasRows(offset: Int, header: IntArray, cells: IntArray, damage: IntArray, reset: Boolean): Boolean {
        var rendered = false
        tryReadFrame { rendered = renderCanvas(it, offset, header, cells, damage, reset) }
        return rendered
    }

    fun clearCanvas() = mutex.withLock {
        if (handle != 0L) releaseCanvas(handle)
    }

    fun images(offset: Int, cellWidth: Float, cellHeight: Float, placements: IntArray): Int {
        var count = -1
        tryReadFrame { count = canvasPlacements(it, offset, cellWidth, cellHeight, placements) }
        return count
    }

    fun bitmap(offset: Int, version: Int, bitmap: Bitmap): Boolean {
        var copied = false
        tryReadFrame { copied = copyCanvasBitmap(it, offset, version, bitmap) }
        return copied
    }

    private inline fun tryReadFrame(read: (Long) -> Unit): Boolean {
        // A new revision schedules a draw as soon as parsing or image decoding completes.
        if (!mutex.tryLock()) return false
        return try {
            if (handle == 0L) false else {
                read(handle)
                true
            }
        } finally {
            mutex.unlock()
        }
    }

    fun cellGeometry(width: Int, height: Int): Unit = mutex.withLock {
        if (handle != 0L) setCellGeometry(handle, width, height)
    }

    fun linkAt(offset: Int, row: Int, column: Int): String? = mutex.withLock {
        if (handle == 0L) null else hyperlink(handle, offset, row, column)?.decodeToString()
    }

    fun spanAt(point: TerminalCell, alternate: Boolean, word: Boolean): TerminalRange? = mutex.withLock {
        if (handle == 0L) return null
        val bounds = selectionSpan(handle, point.row, point.column, alternate, word)
        if (bounds < 0) null else TerminalRange(
            TerminalCell(point.row, bounds ushr 16), TerminalCell(point.row, bounds and 0xffff))
    }

    fun selectedText(range: TerminalRange, alternate: Boolean): String? = mutex.withLock {
        if (handle == 0L) null else copySelection(handle, range.start.row, range.start.column,
            range.end.row, range.end.column, alternate)?.decodeToString()
    }

    fun paste(text: CharSequence): Unit = mutex.withLock {
        if (!interactive || handle == 0L || text.isEmpty()) return
        val input = text.toString().replace("\r\n", "\n").replace('\n', '\r').encodeToByteArray()
        val begin = pasteBoundary(handle, true)
        val end = pasteBoundary(handle, false)
        transmit(if (begin == null && end == null) input else (begin ?: byteArrayOf()) + input + (end ?: byteArrayOf()))
    }

    fun takeClipboard(): Pair<String?, Int>? {
        if (!clipboardPending) return null
        return mutex.withLock {
            if (handle == 0L || !clipboardPending) return null
            clipboardPending = false
            takeClipboardWrite(handle)?.decodeToString() to takeClipboardQuery(handle)
        }
    }

    fun replyToClipboard(mask: Int, value: String?): Unit = mutex.withLock {
        if (interactive && handle != 0L)
            transmit(clipboardResponse(handle, mask, value.orEmpty().encodeToByteArray().takeIf { it.size <= 65536 } ?: ByteArray(0)))
    }

    fun priorityKey(event: KeyEvent): Boolean = mutex.withLock {
        interactive && handle != 0L && KittyKeyboard.hasPriority(event, keyboardFlags(handle))
    }

    fun key(event: KeyEvent): Boolean = mutex.withLock {
        if (!interactive || handle == 0L) return false
        val enhanced = KittyKeyboard.encode(event, keyboardFlags(handle))
        if (enhanced != null) {
            transmit(enhanced)
            return true
        }
        val key = when (event.keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> 1
            KeyEvent.KEYCODE_TAB -> 2
            KeyEvent.KEYCODE_DEL -> 3
            KeyEvent.KEYCODE_ESCAPE -> 4
            KeyEvent.KEYCODE_DPAD_UP -> 5
            KeyEvent.KEYCODE_DPAD_DOWN -> 6
            KeyEvent.KEYCODE_DPAD_LEFT -> 7
            KeyEvent.KEYCODE_DPAD_RIGHT -> 8
            KeyEvent.KEYCODE_INSERT -> 9
            KeyEvent.KEYCODE_FORWARD_DEL -> 10
            KeyEvent.KEYCODE_MOVE_HOME -> 11
            KeyEvent.KEYCODE_MOVE_END -> 12
            KeyEvent.KEYCODE_PAGE_UP -> 13
            KeyEvent.KEYCODE_PAGE_DOWN -> 14
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> 257 + event.keyCode - KeyEvent.KEYCODE_F1
            else -> 0
        }
        val modifiers = (if (event.isShiftPressed) 1 else 0) or (if (event.isAltPressed) 2 else 0) or
            (if (event.isCtrlPressed) 4 else 0)
        val unicode = event.getUnicodeChar(event.metaState and
            (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_ALT_ON).inv())
        if (key == 0 && (unicode <= 0 || !Character.isValidCodePoint(unicode))) return false
        if (event.action == KeyEvent.ACTION_DOWN) transmit(encodeKey(handle, key, unicode, modifiers))
        return true
    }

    fun click(row: Int, column: Int, modifiers: Int): Boolean = mutex.withLock {
        if (!interactive || handle == 0L || row !in 0 until rows || column !in 0 until columns) return false
        val bytes = encodeClick(handle, row, column, modifiers)
        transmit(bytes)
        return bytes != null && bytes.isNotEmpty()
    }

    fun deleteBeforeCursor(count: Int): Unit = mutex.withLock {
        repeat(count) {
            key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            key(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        }
    }

    fun text(text: CharSequence): Unit = mutex.withLock {
        if (interactive && handle != 0L && text.isNotEmpty())
            transmit(KittyKeyboard.commitText(text, keyboardFlags(handle)))
    }

    private fun transmit(bytes: ByteArray?) {
        if (interactive && bytes != null && bytes.isNotEmpty()) send(bytes)
    }

    fun finish(): Unit = mutex.withLock {
        interactive = false
        revision.value++
    }

    override fun close(): Unit = mutex.withLock {
        if (handle != 0L) destroy(handle)
        handle = 0
        finish()
    }

    private external fun create(): Long
    private external fun destroy(handle: Long)
    private external fun feedBytes(handle: Long, bytes: ByteArray, offset: Int, size: Int): ByteArray?
    private external fun applyPalette(handle: Long, colors: IntArray)
    private external fun feedState(handle: Long): Int
    private external fun resolveViewportBackground(handle: Long, inferFromAlternateScreen: Boolean): Int
    private external fun keyboardFlags(handle: Long): Int
    private external fun encodeKey(handle: Long, key: Int, unicode: Int, modifiers: Int): ByteArray?
    private external fun encodeClick(handle: Long, row: Int, column: Int, modifiers: Int): ByteArray?
    private external fun resizeScreen(handle: Long, rows: Int, columns: Int)
    private external fun setCellGeometry(handle: Long, width: Int, height: Int)
    private external fun publishFrame(handle: Long, renderer: Long, offset: Int, header: IntArray, geometry: FloatArray,
        width: Int, height: Int, focus: Int, generation: Int, cursor: Boolean, ring: Boolean,
        selectionStart: Int, selectionEnd: Int, selectionColor: Int, selectionLine: Int, selectionAlternate: Int)
    private external fun selectionSpan(handle: Long, row: Int, column: Int, alternate: Boolean, word: Boolean): Int
    private external fun copySelection(handle: Long, firstRow: Int, firstColumn: Int, lastRow: Int, lastColumn: Int,
        alternate: Boolean): ByteArray?
    private external fun pasteBoundary(handle: Long, begin: Boolean): ByteArray?
    private external fun renderCanvas(handle: Long, offset: Int, header: IntArray, cells: IntArray, damage: IntArray,
                                      reset: Boolean): Boolean
    private external fun releaseCanvas(handle: Long)
    private external fun canvasPlacements(handle: Long, offset: Int, cellWidth: Float, cellHeight: Float,
                                          placements: IntArray): Int
    private external fun copyCanvasBitmap(handle: Long, offset: Int, version: Int, bitmap: Bitmap): Boolean
    private external fun hyperlink(handle: Long, offset: Int, row: Int, column: Int): ByteArray?
    private external fun clipboardResponse(handle: Long, mask: Int, value: ByteArray): ByteArray?
    private external fun takeClipboardWrite(handle: Long): ByteArray?
    private external fun takeClipboardQuery(handle: Long): Int
    private external fun render(handle: Long, offset: Int, destination: IntArray)

    companion object {
        const val initialRows = 25
        const val initialColumns = 100
        const val header = 13
        const val fields = 12
        const val imageCount = 12
        init { System.loadLibrary("walden") }
    }
}
