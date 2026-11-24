package com.dimowner.audiorecorder.v2.transcription

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class RecognitionSpeedTest {
    private var nanos = 0L
    private fun advance(seconds: Long) { nanos += seconds * 1_000_000_000L }

    @Test fun measuresAudioSecondsPerProcessingSecond() {
        val meter = RecognitionSpeedMeter(0) { nanos }
        advance(300) // Audio and model preparation must not affect the result.
        meter.beginChunk()
        advance(30)
        assertEquals(2.0, meter.checkpoint(60 * 16_000)!!, 0.00001)
        advance(100) // Time outside inference is excluded too.
        meter.beginChunk()
        advance(90)
        assertEquals(1.0, meter.checkpoint(120 * 16_000)!!, 0.00001)
    }

    @Test fun resumedAudioDoesNotInflateSpeed() {
        val meter = RecognitionSpeedMeter(240 * 16_000) { nanos }
        advance(100)
        meter.beginChunk()
        advance(120)
        assertEquals(0.5, meter.checkpoint(300 * 16_000)!!, 0.00001)
    }

    @Test fun cancelledFragmentDoesNotCarryOverToNextRun() {
        val cancelled = RecognitionSpeedMeter(60 * 16_000) { nanos }
        cancelled.beginChunk()
        advance(500)
        val retry = RecognitionSpeedMeter(60 * 16_000) { nanos }
        assertNull(retry.checkpoint(60 * 16_000))
        retry.beginChunk()
        advance(30)
        assertEquals(2.0, retry.checkpoint(120 * 16_000)!!, 0.00001)
    }

    @Test fun noCompletedAudioOrElapsedTimeHasNoSpeed() {
        val meter = RecognitionSpeedMeter(0) { nanos }
        assertNull(meter.checkpoint(0))
        meter.beginChunk()
        assertNull(meter.checkpoint(0))
        meter.beginChunk()
        assertNull(meter.checkpoint(16_000))
    }

    @Test fun formatsMultiplierInNotificationLocaleWithoutMisleadingZero() {
        assertEquals("2,0×", formatRecognitionSpeed(2.0, Locale.forLanguageTag("ru")))
        assertEquals("0.5×", formatRecognitionSpeed(0.5, Locale.US))
        assertEquals("<0,1×", formatRecognitionSpeed(0.01, Locale.forLanguageTag("ru")))
        for (speed in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, 0.0, -1.0)) {
            assertEquals("—", formatRecognitionSpeed(speed, Locale.US))
        }
    }

    private fun row(id: Long, phase: String, state: String = Transcript.RUNNING, progress: Int = 50) =
        TranscriptStatus(id, state, "ru", progress, "", "", 1, phase)

    @Test fun resumedPreparationStillShowsSpinnerAndHidesStaleSpeed() {
        val state = transcriptionNotificationState(mapOf(1L to row(1, "preparing")), RecognitionSpeed(1, 2.0))!!
        assertNull(state.progress)
        assertNull(state.speed)
    }

    @Test fun speedBelongsOnlyToCurrentlyRecognizingFileWhileProgressCoversQueue() {
        val rows = mapOf(1L to row(1, "recognizing", Transcript.DONE, 100), 2L to row(2, "recognizing"))
        assertNull(transcriptionNotificationState(rows, RecognitionSpeed(1, 2.0))!!.speed)
        val state = transcriptionNotificationState(rows, RecognitionSpeed(2, 0.5))!!
        assertEquals(0.75f, state.progress!!)
        assertEquals(0.5, state.speed!!, 0.00001)
        assertNull(transcriptionNotificationState(mapOf(1L to row(1, "saving", Transcript.CANCELLED)), RecognitionSpeed(1, 2.0)))
    }
}
