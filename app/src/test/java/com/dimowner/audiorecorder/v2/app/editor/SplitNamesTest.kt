package com.dimowner.audiorecorder.v2.app.editor

import org.junit.Assert.*
import org.junit.Test

class SplitNamesTest {
    @Test fun proposedNamesIncludeTheActualOutputFormat() {
        assertEquals(listOf("Meeting — 1.wav", "Meeting — 2.wav"), proposedSplitNames("Meeting", splitOutputExtension("mp3")))
        assertEquals("m4a", splitOutputExtension("AAC"))
        assertEquals("3gp", splitOutputExtension("amr"))
    }
    @Test fun namesMustBeDifferentValidFilesWithTheExpectedExtension() {
        assertTrue(validSplitNames(listOf("Начало.wav", "Конец.wav"), "wav"))
        for (names in listOf(listOf("one.wav", "ONE.WAV"), listOf("../one.wav", "two.wav"),
            listOf("one.mp3", "two.wav"), listOf(".wav", "two.wav"), listOf("one.wav"))) {
            assertFalse(names.toString(), validSplitNames(names, "wav"))
        }
    }
}
