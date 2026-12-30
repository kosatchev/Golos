package com.dimowner.audiorecorder.v2.transcription

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

class SpeechChunkBoundaryTest {
    private fun speech(seconds: Int) = FloatArray(seconds * 16000) { (sin(it * 0.11) * 0.4).toFloat() }

    @Test fun aQuietGapIsPreferredOverCuttingSpeechAtTheTargetTime() {
        val samples = speech(40)
        samples.fill(0f, 25 * 16000, 26 * 16000)
        val cut = quietChunkBoundary(samples)
        assertTrue(cut in (25 * 16000 + 1600)..(26 * 16000 - 1600))
        assertTrue(samples.sliceArray(cut - 1600 until cut + 1600).all { it == 0f })
    }

    @Test fun continuousSpeechStillMakesBoundedProgressAndKeepsLookAhead() {
        val samples = FloatArray(40 * 16000) { 0.4f }
        val cut = quietChunkBoundary(samples)
        assertEquals(30 * 16000, cut)
        assertTrue(cut < samples.size - 5 * 16000)
        assertEquals(100, quietChunkBoundary(FloatArray(100) { 0.4f }))
    }

    @Test fun theQuietestIntervalIsUsedWhenBackgroundNoisePreventsSilenceDetection() {
        val samples = FloatArray(40 * 16000) { 0.4f }
        samples.fill(0.08f, 32 * 16000, 33 * 16000)
        val cut = quietChunkBoundary(samples)
        assertTrue(cut in (32 * 16000 + 1600)..(33 * 16000 - 1600))
    }

    @Test fun windowingDoesNotSkipOrReplaySamplesAndFlushesTheFinalTail() {
        val samples = speech(143)
        for (second in listOf(26, 57, 88, 119)) samples.fill(0f, second * 16000, (second + 1) * 16000)
        var completed = 0L
        var calls = 0
        var finalCalls = 0
        val windows = SpeechWindowBuffer(0, RecognitionModel.GIGAAM.windowSamples) { input, base, final ->
            assertEquals(completed, base)
            val count = prepareSpeechChunk(RecognitionModel.GIGAAM, input, final).sampleCount
            for (i in 0 until count) assertEquals(samples[(base + i).toInt()], input[i], 0f)
            if (!final) assertTrue(count <= 35 * 16000)
            if (final) finalCalls++
            completed += count
            calls++
            count
        }
        for (start in samples.indices step 32768) {
            windows.accept(samples.copyOfRange(start, minOf(start + 32768, samples.size)), start.toLong())
        }
        windows.finish()
        assertEquals(samples.size.toLong(), completed)
        assertTrue(calls >= 4)
        assertEquals(1, finalCalls)
    }
}
