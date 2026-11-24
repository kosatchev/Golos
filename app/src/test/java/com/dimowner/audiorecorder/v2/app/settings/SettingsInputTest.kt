package com.dimowner.audiorecorder.v2.app.settings

import com.dimowner.audiorecorder.v2.data.model.RecordingFormat
import org.junit.Assert.*
import org.junit.Test

class SettingsInputTest {
    @Test fun durationIsElapsedHoursAndMinutesRatherThanTimeOfDay() {
        assertEquals(90, parseDurationMinutes("1", "30"))
        assertEquals(1, parseDurationMinutes("", "1"))
        assertEquals(120, parseDurationMinutes("2", ""))
        assertEquals(1439, parseDurationMinutes("23", "59"))
    }
    @Test fun zeroNegativeOverflowAndOutOfRangePartsCannotBeSaved() {
        for ((h,m) in listOf("" to "", "0" to "0", "24" to "0", "0" to "60", "-1" to "30",
            "1" to "-1", "999999999999999" to "0", "abc" to "1")) assertNull(parseDurationMinutes(h,m))
    }
    @Test fun nameExamplesUseTheSelectedFormatAndPreserveDotsInTheName() {
        assertEquals("meeting.2026.wav", nameExampleForFormat("meeting.2026.m4a", RecordingFormat.Wav))
        assertEquals("meeting.3gp", nameExampleForFormat("meeting.m4a", RecordingFormat.ThreeGp))
        assertEquals("meeting.m4a", nameExampleForFormat("meeting.m4a", RecordingFormat.M4a))
    }
}
