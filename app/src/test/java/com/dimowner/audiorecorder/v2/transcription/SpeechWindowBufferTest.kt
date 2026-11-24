package com.dimowner.audiorecorder.v2.transcription

import org.junit.Assert.*
import org.junit.Test

class SpeechWindowBufferTest {
    @Test fun arbitraryDecoderBoundariesKeepEverySampleExactlyOnce() {
        val input = FloatArray(55) { it.toFloat() }
        val output = mutableListOf<Float>()
        var next = 0L
        var maxBuffered = 0
        val windows = SpeechWindowBuffer(0, 12) { samples, offset, final ->
            assertEquals(next, offset)
            maxBuffered = maxOf(maxBuffered, samples.size)
            val consumed = if (final) samples.size else samples.size - 4
            output += samples.take(consumed)
            next += consumed
            consumed
        }
        for (start in input.indices step 7) windows.accept(input.copyOfRange(start, minOf(start + 7, input.size)), start.toLong())
        windows.finish()
        assertEquals(input.toList(), output)
        assertTrue(maxBuffered <= 18)
    }
    @Test fun checkpointInsideDecodedChunkSkipsOnlyCommittedSamples() {
        val output = mutableListOf<Float>()
        val windows = SpeechWindowBuffer(17, 12) { samples, _, final ->
            val consumed = if (final) samples.size else samples.size - 3
            output += samples.take(consumed); consumed
        }
        for (start in 0 until 40 step 8) windows.accept(FloatArray(8) { (start + it).toFloat() }, start.toLong())
        windows.finish()
        assertEquals((17 until 40).map { it.toFloat() }, output)
    }
    @Test fun decoderGapAndNonAdvancingNativeWindowAreRejected() {
        val gap = SpeechWindowBuffer(0, 4) { samples, _, _ -> samples.size }
        assertThrows(IllegalArgumentException::class.java) { gap.accept(floatArrayOf(1f), 2) }
        val stalled = SpeechWindowBuffer(0, 4) { _, _, _ -> 0 }
        assertThrows(IllegalArgumentException::class.java) { stalled.accept(FloatArray(4), 0) }
    }
}
