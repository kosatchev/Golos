package com.dimowner.audiorecorder.v2.audio

import org.junit.Assert.*
import org.junit.Test

class PlaybackIntervalTest {
    @Test fun missingMarkersUseFileEdgesAndResetKeepsRepeat() {
        val full = PlaybackInterval("test.wav", 5000)
        assertFalse(full.hasMarkers)
        assertEquals(0L, full.start); assertEquals(5000L, full.end)
        val a = full.marker(1000, true)!!
        assertEquals(5000L, a.end); assertNull(a.b)
        val b = full.marker(3000, false)!!
        assertEquals(0L, b.start); assertNull(b.a)
        assertEquals(full.copy(repeat = true), a.copy(repeat = true).reset())
    }
    @Test fun invalidOrderingCannotMoveTheOtherMarker() {
        val range = PlaybackInterval("test.wav", 5000, 1000, 3000)
        assertNull(range.marker(3000, true)); assertNull(range.marker(500, false))
        assertEquals(1000L, range.playPosition(3000))
        assertEquals(2500L, range.playPosition(2500))
        assertEquals(1000L, range.seekPosition(0))
    }
    @Test fun tapsMoveTheOtherEdgeWhenThePreferredOneWouldCross() {
        val range = PlaybackInterval("test.wav", 5000, 1000, 3000)
        assertEquals(range.copy(b = 4000), range.markerForTap(4000, true))
        assertEquals(range.copy(a = 500), range.markerForTap(500, false))
        assertEquals(range.copy(b = 5000), range.markerForTap(5000, true))
        assertEquals(range.copy(a = 0), range.markerForTap(0, false))
        assertEquals(range, range.markerForTap(3000, true))
        assertEquals(range, range.markerForTap(1000, false))
    }

}
