package com.dimowner.audiorecorder.v2.editing

import java.nio.ByteBuffer

/** Storage framing (RFC 4867, section 5.3). Extractors may bundle many 20 ms frames. */
internal object AmrFrames {
    data class Frame(val offset: Int, val size: Int)
    private val narrowBits = intArrayOf(95, 103, 118, 134, 148, 159, 204, 244, 39, 43, 38, 37, -1, -1, -1, 0)
    private val wideBits = intArrayOf(132, 177, 253, 285, 317, 365, 397, 461, 477, 40, -1, -1, -1, -1, 0, 0)
    fun parse(buffer: ByteBuffer, size: Int, wideband: Boolean): List<Frame> {
        require(size > 0 && size <= buffer.limit())
        val bits = if (wideband) wideBits else narrowBits
        val result = mutableListOf<Frame>()
        var offset = 0
        while (offset < size) {
            val header = buffer.get(offset).toInt() and 255
            require(header and 0x83 == 0) { "Invalid AMR frame header" }
            val length = bits[(header shr 3) and 15]
            require(length >= 0) { "Reserved AMR frame type" }
            val bytes = (length + 7) / 8 + 1
            require(offset + bytes <= size) { "Incomplete AMR frame" }
            result += Frame(offset, bytes)
            offset += bytes
        }
        return result
    }
}
