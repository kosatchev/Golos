package com.dimowner.audiorecorder.v2.transcription

import org.junit.Assert.*
import org.junit.Test

class SpeechChunkTest {
    @Test fun parakeetReceivesTheOriginalBufferAndTheOriginalFinalFlag() {
        val original = FloatArray(40 * 16000) { 0.4f }
        for (final in listOf(false, true)) {
            val chunk = prepareSpeechChunk(RecognitionModel.PARAKEET, original, final)
            assertSame(original, chunk.pcm)
            assertEquals(final, chunk.complete)
        }
    }

    @Test fun gigaamCompletesTheQuietPrefixWhileRetainingTheUnfinishedTail() {
        val original = FloatArray(40 * 16000) { 0.4f }
        original.fill(0f, 28 * 16000, 29 * 16000)
        val chunk = prepareSpeechChunk(RecognitionModel.GIGAAM, original, false)
        assertTrue(chunk.complete)
        assertTrue(chunk.pcm.size in (28 * 16000 + 1600)..(29 * 16000 - 1600))
        assertArrayEquals(original.copyOfRange(0, chunk.pcm.size), chunk.pcm, 0f)
        assertTrue(original.size - chunk.pcm.size >= 5 * 16000)
    }

    @Test fun tinyAsrUsesTheSamePauseAsGigaamAndFlushesTheEntireTail() {
        val samples = FloatArray(40 * 16000) { 0.4f }
        samples.fill(0f, 27 * 16000, 28 * 16000)
        val count = prepareSpeechChunk(RecognitionModel.GIGAAM, samples, false).sampleCount
        for (model in listOf(RecognitionModel.TINYASR_SMALL, RecognitionModel.TINYASR_MEDIUM, RecognitionModel.TINYASR_LARGE)) {
            assertEquals(count, prepareSpeechChunk(model, samples, false).sampleCount)
            assertEquals(samples.size, prepareSpeechChunk(model, samples, true).sampleCount)
        }
    }

    @Test fun theFinalGigaamChunkRetainsEveryRemainingSample() {
        val original = FloatArray(31 * 16000) { it / 1000000f }
        val chunk = prepareSpeechChunk(RecognitionModel.GIGAAM, original, true)
        assertSame(original, chunk.pcm)
        assertTrue(chunk.complete)
    }
}
