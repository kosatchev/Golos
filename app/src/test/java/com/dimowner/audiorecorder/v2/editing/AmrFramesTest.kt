package com.dimowner.audiorecorder.v2.editing

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class AmrFramesTest {
    @Test fun splitsAnExtractorBundleIntoIndividualNarrowbandFrames() {
        val bytes = ByteArray(800) { if (it % 32 == 0) 0x3c else 0x55 }
        val frames = AmrFrames.parse(ByteBuffer.wrap(bytes), bytes.size, false)
        assertEquals(25, frames.size)
        assertEquals((0 until 25).map { AmrFrames.Frame(it * 32, 32) }, frames)
    }
    @Test fun widebandSpeechSidAndNoDataHaveIndependentSizes() {
        val speech = ByteArray(61).apply { this[0] = 0x44 }
        val sid = ByteArray(6).apply { this[0] = 0x4c }
        val bytes = speech + sid + byteArrayOf(0x7c)
        assertEquals(listOf(AmrFrames.Frame(0, 61), AmrFrames.Frame(61, 6), AmrFrames.Frame(67, 1)),
            AmrFrames.parse(ByteBuffer.wrap(bytes), bytes.size, true))
    }
    @Test fun partialReservedAndInvalidHeaderFramesAreRejected() {
        for (bytes in listOf(byteArrayOf(0x44), byteArrayOf(0x54), byteArrayOf(0x80.toByte()))) {
            assertThrows(IllegalArgumentException::class.java) { AmrFrames.parse(ByteBuffer.wrap(bytes), bytes.size, true) }
        }
    }
}
