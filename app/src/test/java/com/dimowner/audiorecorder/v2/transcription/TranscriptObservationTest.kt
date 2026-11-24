package com.dimowner.audiorecorder.v2.transcription

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class TranscriptObservationTest {
    @Test fun progressOfAnotherRecordingDoesNotUpdateTheObservedRow() = runBlocking {
        val first = TranscriptStatus(1, Transcript.RUNNING, "auto", 0, "", "", 1)
        val second = first.copy(recordId = 2)
        val source = MutableStateFlow(mapOf(1L to first, 2L to second))
        val values = mutableListOf<TranscriptStatus?>()
        val observer = launch(start = CoroutineStart.UNDISPATCHED) { source.recordStatus(1).take(2).toList(values) }
        source.value = mapOf(1L to first, 2L to second.copy(progress = 50))
        yield()
        assertEquals(listOf(first), values)
        source.value = source.value + (1L to first.copy(progress = 30))
        observer.join()
        assertEquals(listOf(first, first.copy(progress = 30)), values)
    }
}
