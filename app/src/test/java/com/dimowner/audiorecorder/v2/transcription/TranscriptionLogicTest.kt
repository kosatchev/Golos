package com.dimowner.audiorecorder.v2.transcription

import org.junit.Assert.*
import org.junit.Test

class TranscriptionLogicTest {
    @Test fun downsamplingKeepsTimeAndSamplesAcrossBoundaries() {
        val output = mutableListOf<Float>()
        val resampler = MonoResampler(48000) { output += it }
        repeat(48000) { resampler.accept(it.toFloat()) }
        assertEquals(16000, output.size)
        assertEquals(0f, output.first())
        assertEquals(47997f, output.last())
    }
    @Test fun upsamplingInterpolatesWithoutRepeatingBoundarySamples() {
        val output = mutableListOf<Float>()
        val resampler = MonoResampler(8000) { output += it }
        resampler.accept(0f); resampler.accept(1f); resampler.accept(0f)
        assertEquals(listOf(0f, 0.5f, 1f, 0.5f, 0f), output)
    }
    @Test fun sharedStorageIsDeterminedFromLocationWithDirectoryBoundaries() {
        val roots = listOf("/data/user/0/app/files", "/storage/emulated/0/Android/data/app/files")
        assertFalse(isSharedRecording("/data/user/0/app/files/audio.m4a", roots))
        assertFalse(isSharedRecording("/storage/emulated/0/Android/data/app/files/audio.m4a", roots))
        assertTrue(isSharedRecording("/data/user/0/app/files-other/audio.m4a", roots))
        assertTrue(isSharedRecording("/storage/emulated/0/Recordings/audio.m4a", roots))
        assertTrue(isSharedRecording("content://provider/audio", roots))
    }
    @Test fun aggregateTracksOneBatchAndDisappearsWhenNothingIsActive() {
        fun row(id: Long, state: String, progress: Int, batch: Long = 2) = TranscriptStatus(id, state, "ru", progress, "", "", batch)
        assertNull(aggregateProgress(listOf(row(1, Transcript.DONE, 100))))
        assertEquals(0.5f, aggregateProgress(listOf(row(1, Transcript.DONE, 100), row(2, Transcript.QUEUED, 0)))!!)
        assertEquals(0.25f, aggregateProgress(listOf(row(1, Transcript.DONE, 100, 1), row(2, Transcript.RUNNING, 25)))!!)
    }
}
