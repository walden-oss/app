package com.w57736e.walden.runtime

import java.io.InputStream
import java.util.Objects

internal enum class GuestNotice {
    CHROOT_READY, CHROOT_PROC_FALLBACK,
    DBUS_MISSING, DBUS_START_FAILED, DBUS_PYTHON_MISSING, DBUS_PROVIDERS_FAILED, DBUS_READY,
}

internal data class GuestEvent(val notice: GuestNotice, val evidence: String?)

/** Removes launcher records before sending bytes to either the VT screen or the session transcript. */
internal class GuestOutput(
    private val source: InputStream,
    private val notice: (GuestEvent) -> Unit = {},
) : InputStream() {
    private val input = ByteArray(8192)
    private val packet = ByteArray(320)
    private val output = ByteArray(input.size + packet.size)
    private var packetSize = 0
    private var position = 0
    private var length = 0
    private val single = ByteArray(1)

    override fun read(): Int = if (read(single, 0, 1) == 1) single[0].toInt() and 255 else -1

    override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
        Objects.checkFromIndexSize(offset, count, buffer.size)
        if (count == 0) return 0
        if (position == length && !refill()) return -1
        val size = minOf(count, length - position)
        output.copyInto(buffer, offset, position, position + size)
        position += size
        return size
    }

    override fun close() = source.close()

    private fun refill(): Boolean {
        position = 0
        length = 0
        while (length == 0) {
            val size = source.read(input)
            if (size < 0) {
                forwardPacket()
                return length != 0
            }
            for (index in 0 until size) {
                val byte = input[index]
                if (byte == recordStart) {
                    forwardPacket()
                    packet[packetSize++] = byte
                } else if (packetSize == 0) {
                    output[length++] = byte
                } else {
                    packet[packetSize++] = byte
                    if (packetSize <= prefix.size + 1 && byte != prefix[packetSize - 2]) {
                        forwardPacket()
                    } else if (byte == recordEnd) {
                        val text = String(packet, 1 + prefix.size, packetSize - 2 - prefix.size, Charsets.UTF_8)
                        val event = records[text.substringBefore('\t')]
                        if (event == null) forwardPacket()
                        else {
                            packetSize = 0
                            val evidence = text.substringAfter('\t', "").filterNot(Char::isISOControl).ifBlank { null }
                            notice(GuestEvent(event, evidence))
                        }
                    } else if (packetSize == packet.size) forwardPacket()
                }
            }
        }
        return true
    }

    private fun forwardPacket() {
        packet.copyInto(output, length, 0, packetSize)
        length += packetSize
        packetSize = 0
    }

    private companion object {
        const val recordStart: Byte = 0x1e
        const val recordEnd: Byte = 0x1f
        val prefix = "WALDEN:".toByteArray(Charsets.US_ASCII)
        val records = GuestNotice.entries.associateBy { it.name }
    }
}
