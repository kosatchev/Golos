package com.dimowner.audiorecorder.v2.transcription

import org.junit.Assert.*
import org.junit.Test

class WeightedProgressTest {
    private fun row(id: Long, duration: Long, state: String, percent: Int, batch: Long = 1) =
        TranscriptStatus(id, state, "auto", percent, "", "", batch, audioDurationMs = duration)

    @Test fun oneMinuteCompletedOutOfTenIsTenPercent() {
        assertEquals(0.1f, aggregateProgress(listOf(row(1, 60_000, Transcript.DONE, 100),
            row(2, 540_000, Transcript.RUNNING, 0)))!!, 0.00001f)
        assertEquals(0.55f, aggregateProgress(listOf(row(1, 60_000, Transcript.DONE, 100),
            row(2, 540_000, Transcript.RUNNING, 50)))!!, 0.00001f)
    }
    @Test fun cancellationLeavesScopeAndFailureIsNotSuccess() {
        val rows = listOf(row(1, 900_000, Transcript.CANCELLED, 0), row(2, 60_000, Transcript.RUNNING, 50))
        assertEquals(0.5f, aggregateProgress(rows)!!)
        assertEquals(0.25f, aggregateProgress(listOf(row(1, 60_000, Transcript.FAILED, 0),
            row(2, 60_000, Transcript.RUNNING, 50)))!!)
    }
    @Test fun previousBatchAndOverflowCannotDistortCurrentProgress() {
        val rows = listOf(row(1, Long.MAX_VALUE, Transcript.DONE, 100, 1),
            row(2, Long.MAX_VALUE, Transcript.RUNNING, 50, 2), row(3, Long.MAX_VALUE, Transcript.QUEUED, 0, 2))
        assertEquals(0.25f, aggregateProgress(rows)!!)
        assertNull(aggregateProgress(listOf(row(1, 60_000, Transcript.DONE, 100))))
    }
}
