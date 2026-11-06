package com.dimowner.audiorecorder.v2.editing

import org.junit.Assert.*
import org.junit.Test

class AudioSegmentsTest {
    @Test fun deleteThenTrimAndGainKeepSourceCoordinates() {
        val original = listOf(AudioSegment(0, 10_000))
        val deleted = original.remove(2000, 6000)
        assertEquals(listOf(AudioSegment(0, 2000), AudioSegment(6000, 10_000)), deleted)
        val trimmed = deleted.slice(1000, 4000)
        assertEquals(listOf(AudioSegment(1000, 2000), AudioSegment(6000, 8000)), trimmed)
        assertEquals(listOf(AudioSegment(1000, 1500), AudioSegment(1500, 2000, 6f),
            AudioSegment(6000, 7000, 6f), AudioSegment(7000, 8000)), trimmed.amplify(500, 2000, 6f))
        assertEquals(6000L, deleted.sourcePosition(2000))
        assertEquals(10_000L, deleted.sourcePosition(6000))
    }
    @Test fun reverseGainMergesSegmentsAndJsonRetainsExactEdits() {
        val source = listOf(AudioSegment(0, 3000))
        val gained = source.amplify(500, 1500, 4f)
        assertEquals(source, gained.amplify(500, 1500, -4f))
        assertEquals(gained, AudioSegments.decode(AudioSegments.encode(gained), 3000))
    }
    @Test fun invalidTimelinesAndDeletingEverythingAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { listOf(AudioSegment(0, 10)).remove(0, 10) }
        assertThrows(IllegalArgumentException::class.java) { listOf(AudioSegment(0, 10, Float.NaN)).validateSegments(10) }
        assertThrows(IllegalArgumentException::class.java) { listOf(AudioSegment(0, 10), AudioSegment(5, 20)).validateSegments(20) }
        assertThrows(IllegalArgumentException::class.java) { listOf(AudioSegment(0, 30)).validateSegments(20) }
    }
}
