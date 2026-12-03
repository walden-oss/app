package com.w57736e.walden.runtime

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class TerminalInputTest {
    private class Pipe : Process() {
        val bytes = ByteArrayOutputStream()
        override fun getOutputStream() = bytes
        override fun getInputStream() = ByteArrayInputStream(byteArrayOf())
        override fun getErrorStream() = inputStream
        override fun waitFor() = 0
        override fun exitValue() = 0
        override fun destroy() {}
    }

    @Test fun lastResizeSurvivesFullInputQueueAndPreservesKeyOrder() = runBlocking {
        val input = TerminalInput()
        val expected = Pipe()
        val frames = SessionHandle(expected)
        frames.resize(37, 120)
        var key = 0
        while (true) {
            val bytes = byteArrayOf((key++).toByte())
            if (!input.send(bytes)) break
            frames.send(bytes)
        }
        input.resize(25, 101)
        input.resize(37, 120)
        val actual = Pipe()
        val writer = launch(start = CoroutineStart.UNDISPATCHED) { input.writeTo(SessionHandle(actual)) }
        writer.cancelAndJoin()
        assertArrayEquals(expected.bytes.toByteArray(), actual.bytes.toByteArray())
    }
}
