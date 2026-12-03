package com.w57736e.walden.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

internal class SessionTranscript(scope: CoroutineScope, capacity: Int) {
    private val buffer = CharArray(capacity)
    private var next = 0
    private var size = 0
    private val updates = Channel<Unit>(Channel.CONFLATED)
    private val published = MutableStateFlow("")
    private val tail = MutableStateFlow("")
    val text = published.asStateFlow()
    val latestLine = tail.asStateFlow()

    init {
        scope.launch(Dispatchers.Default) {
            combine(published.subscriptionCount, tail.subscriptionCount) { all, line -> (all > 0) to (line > 0) }
                .distinctUntilChanged().collectLatest { (all, line) ->
                if (all || line) {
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
        publish()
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
    fun snapshot(): String = slice(0, size)

    private fun index(offset: Int) = (next - size + buffer.size + offset) % buffer.size

    private fun slice(start: Int, length: Int): String {
        val first = index(start)
        val prefix = minOf(length, buffer.size - first)
        return if (prefix == length) buffer.concatToString(first, first + length)
        else buildString(length) {
            append(buffer, first, prefix)
            append(buffer, 0, length - prefix)
        }
    }

    @Synchronized
    private fun publish() {
        if (published.subscriptionCount.value > 0) published.value = snapshot()
        if (tail.subscriptionCount.value > 0) {
            var end = size
            while (end > 0 && buffer[index(end - 1)].isWhitespace()) end--
            var start = end
            while (start > 0 && buffer[index(start - 1)] != '\n' && buffer[index(start - 1)] != '\r') start--
            tail.value = slice(start, minOf(end - start, 2048))
        }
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
