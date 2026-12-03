package com.w57736e.walden.runtime

import java.io.IOException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select

internal class TerminalInput {
    private data class Size(val rows: Int, val columns: Int)
    private val sizes = Channel<Size>(Channel.CONFLATED)
    private val keys = Channel<ByteArray>(keyCapacity)

    fun resize(rows: Int, columns: Int) { sizes.trySend(Size(rows, columns)) }
    fun send(bytes: ByteArray) = keys.trySend(bytes).isSuccess

    suspend fun writeTo(session: SessionHandle) {
        try {
            while (currentCoroutineContext().isActive) select<Unit> {
                sizes.onReceive { session.resize(it.rows, it.columns) }
                keys.onReceive { session.send(it) }
            }
        } catch (_: IOException) {
            // The PTY closed its input pipe.
        }
    }

    private companion object { const val keyCapacity = 256 }
}
