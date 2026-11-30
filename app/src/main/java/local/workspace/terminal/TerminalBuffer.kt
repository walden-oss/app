package local.workspace.terminal

import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import local.workspace.model.TerminalPalette
import java.io.Closeable

/** Owns one VT screen and its keyboard encoder for an interactive shell. */
internal class TerminalBuffer(
    private val onResize: (Int, Int) -> Unit = { _, _ -> },
    private val send: (ByteArray) -> Unit,
) : Closeable {
    private var handle = create()
    val revision = MutableStateFlow(0)
    @Volatile var interactive = true
        private set

    @Synchronized
    fun feed(bytes: ByteArray, length: Int) {
        if (handle == 0L) return
        transmit(feedBytes(handle, bytes, length))
        revision.value++
    }

    private var columns = initialColumns
    private var palette = TerminalPalette.Classic

    @Synchronized
    fun updatePalette(value: TerminalPalette) {
        if (handle == 0L || value == palette) return
        palette = value
        applyPalette(handle, value.colors().toIntArray())
    }

    @Synchronized
    fun resize(columns: Int, replay: ByteArray?): Boolean {
        if (handle == 0L || this.columns == columns && replay == null) return false
        if (replay != null) {
            destroy(handle)
            handle = create()
            applyPalette(handle, palette.colors().toIntArray())
        }
        this.columns = columns
        resizeScreen(handle, rows, columns)
        if (replay != null) feedBytes(handle, replay, replay.size)
        if (interactive) sendSize()
        revision.value++
        return true
    }

    @Synchronized
    fun sendSize() = onResize(rows, columns)

    @Synchronized
    fun snapshot(offset: Int, screen: IntArray) {
        if (handle != 0L) render(handle, offset, screen)
    }

    @Synchronized
    fun priorityKey(event: KeyEvent): Boolean = interactive && handle != 0L &&
        KittyKeyboard.hasPriority(event, keyboardFlags(handle))

    @Synchronized
    fun key(event: KeyEvent): Boolean {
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

    @Synchronized
    fun deleteBeforeCursor(count: Int) {
        repeat(count) {
            key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            key(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        }
    }

    @Synchronized
    fun text(text: CharSequence) {
        if (interactive && handle != 0L && text.isNotEmpty())
            transmit(KittyKeyboard.commitText(text, keyboardFlags(handle)))
    }

    private fun transmit(bytes: ByteArray) {
        if (interactive && bytes.isNotEmpty()) send(bytes)
    }

    @Synchronized
    fun finish() {
        interactive = false
        revision.value++
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0
        finish()
    }

    private external fun create(): Long
    private external fun destroy(handle: Long)
    private external fun feedBytes(handle: Long, bytes: ByteArray, size: Int): ByteArray
    private external fun applyPalette(handle: Long, colors: IntArray)
    private external fun keyboardFlags(handle: Long): Int
    private external fun encodeKey(handle: Long, key: Int, unicode: Int, modifiers: Int): ByteArray
    private external fun resizeScreen(handle: Long, rows: Int, columns: Int)
    private external fun render(handle: Long, offset: Int, destination: IntArray)

    companion object {
        const val rows = 25
        const val initialColumns = 100
        const val header = 11
        const val fields = 10
        init { System.loadLibrary("workspace_terminal") }
    }
}
