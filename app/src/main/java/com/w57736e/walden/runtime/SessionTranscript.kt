package com.w57736e.walden.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal class SessionTranscript(scope: CoroutineScope, capacity: Int) {
    private val buffer = CharArray(capacity)
    private var next = 0
    private var size = 0
    private val updates = Channel<Unit>(Channel.CONFLATED)
    private val published = MutableStateFlow("")
    val text = published.asStateFlow()

    init {
        scope.launch(Dispatchers.Default) {
            published.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { subscribed ->
                if (subscribed) {
                    publish()
                    for (ignored in updates) {
                        delay(125)
                        publish()
                    }
                }
            }
        }
    }

    @Synchronized
    fun reset(text: String = "") {
        next = 0
        size = 0
        if (text.isNotEmpty()) write(text, newline = false)
        if (published.subscriptionCount.value > 0) publish()
    }

    @Synchronized
    fun appendLine(text: String) {
        write(text, newline = true)
        updates.trySend(Unit)
    }

    @Synchronized
    fun append(chars: CharArray, count: Int) {
        var start = (count - buffer.size).coerceAtLeast(0)
        while (start < count) {
            val span = minOf(count - start, buffer.size - next)
            chars.copyInto(buffer, next, start, start + span)
            advance(span)
            start += span
        }
        updates.trySend(Unit)
    }

    @Synchronized
    fun snapshot(): String {
        val first = (next - size + buffer.size) % buffer.size
        val prefix = minOf(size, buffer.size - first)
        return if (prefix == size) buffer.concatToString(first, first + size)
        else buildString(size) {
            append(buffer, first, prefix)
            append(buffer, 0, size - prefix)
        }
    }

    @Synchronized
    private fun publish() {
        published.value = snapshot()
    }

    private fun write(text: String, newline: Boolean) {
        var start = (text.length - buffer.size).coerceAtLeast(0)
        while (start < text.length) {
            val span = minOf(text.length - start, buffer.size - next)
            text.toCharArray(buffer, next, start, start + span)
            advance(span)
            start += span
        }
        if (newline) {
            buffer[next] = '\n'
            advance(1)
        }
    }

    private fun advance(count: Int) {
        next = (next + count) % buffer.size
        size = minOf(buffer.size, size + count)
    }
}
