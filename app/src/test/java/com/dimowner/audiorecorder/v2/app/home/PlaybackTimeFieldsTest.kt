package com.dimowner.audiorecorder.v2.app.home

import org.junit.Assert.*
import org.junit.Test

class PlaybackTimeFieldsTest {
    @Test fun shortAndLongRecordingsUseThreeOrFourPaddedFields() {
        assertEquals(listOf("01", "23", "456"), playbackTimeFields(83_456, 300_000))
        assertEquals(listOf("00", "01", "23", "456"), playbackTimeFields(83_456, 3_600_000))
        assertEquals(listOf("123", "02", "03", "004"), playbackTimeFields(442_923_004, 450_000_000))
    }

    @Test fun millisecondsAreAnIntegerRatherThanDecimalFraction() {
        assertEquals(83_005L, parsePlaybackTimeFields(listOf("01", "23", "5"), 300_000))
        assertEquals(3_723_050L, parsePlaybackTimeFields(listOf("1", "02", "03", "50"), 5_000_000))
    }

    @Test fun numericInputFiltersTypingAndPastesAndLimitsEachFieldWidth() {
        assertEquals("12", numericPlaybackTimeField("1a2b3", 2))
        assertEquals("005", numericPlaybackTimeField("00.5 ms", 3))
        assertEquals("", numericPlaybackTimeField("abc", 3))
        assertEquals("", numericPlaybackTimeField("", 2))
    }

    @Test fun invalidOrIncompleteTimesCannotSeek() {
        for (fields in listOf(listOf("", "01", "000"), listOf("60", "00", "000"),
            listOf("00", "60", "000"), listOf("00", "00", "1000"), listOf("00", "01a", "000"),
            listOf("1", "00", "00", "000"), listOf("00", "00"))) {
            assertNull(fields.toString(), parsePlaybackTimeFields(fields, 300_000))
        }
        assertNull(parsePlaybackTimeFields(listOf("00", "01", "001"), 1000))
        assertEquals(1000L, parsePlaybackTimeFields(listOf("00", "01", "000"), 1000))
        assertEquals(0L, parsePlaybackTimeFields(listOf("00", "00", "000"), 0))
    }

    @Test fun fieldRoundTripsRespectDurationAndDoNotOverflow() {
        for (value in listOf(0L, 1L, 59_999L, 3_599_999L, 3_600_000L, 442_923_004L, Long.MAX_VALUE)) {
            assertEquals(value, parsePlaybackTimeFields(playbackTimeFields(value, value), value))
        }
        assertNull(parsePlaybackTimeFields(listOf("999999999999999999999", "00", "00", "000"), Long.MAX_VALUE))
        val beyondEnd = playbackTimeFields(Long.MAX_VALUE, Long.MAX_VALUE).toMutableList().apply { this[3] = "999" }
        assertNull(parsePlaybackTimeFields(beyondEnd, Long.MAX_VALUE))
        assertEquals(listOf("00", "00", "000"), playbackTimeFields(-1, 300_000))
    }
    @Test fun thePlayerUsesWholeSecondsWhileTheEditorRetainsMilliseconds() {
        assertEquals(listOf("01", "23"), playbackTimeFields(83_456, 300_000, false))
        assertEquals(listOf("01", "02", "03"), playbackTimeFields(3_723_456, 5_000_000, false))
        assertEquals(83_000L, parsePlaybackTimeFields(listOf("01", "23"), 300_000, false))
        assertEquals(3_723_000L, parsePlaybackTimeFields(listOf("01", "02", "03"), 5_000_000, false))
        assertNull(parsePlaybackTimeFields(listOf("00", "60"), 300_000, false))
        assertNull(parsePlaybackTimeFields(listOf("00", "00", "000"), 300_000, false))
        assertNull(parsePlaybackTimeFields(listOf("00", "02"), 1500, false))
    }

}
