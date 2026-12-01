package com.dimowner.audiorecorder.v2.audio

import com.dimowner.audiorecorder.v2.data.model.RecordingFormat
import org.junit.Assert.*
import org.junit.Test

class RecordingSpaceBudgetTest {
    @Test fun lowSpaceGateUsesTenSecondsForBothPcmAndCompressedAudio() {
        for ((format, bytesPerSecond) in listOf(RecordingFormat.Wav to 176400L, RecordingFormat.M4a to 16000L)) {
            for (seconds in listOf(0L, 9L, 10L, 11L, 60L)) {
                val remaining = RecordingSpaceBudget.seconds(seconds * bytesPerSecond, format, 44100, 128000, 2)
                assertEquals(seconds, remaining)
                assertEquals(seconds >= 10, RecordingSpaceBudget.enough(remaining))
            }
        }
    }
}
