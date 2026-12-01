package com.dimowner.audiorecorder.v2.audio

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2Impl
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class RecordingProcessLifetimeTest {
    @Test fun aNewProcessRetiresOnlyTheInterruptedRecordingSession() {
        val prefs = PrefsV2Impl(ApplicationProvider.getApplicationContext())
        prefs.fullPreferenceReset()
        prefs.recordedRecordId = 42
        prefs.recordedRecordPartCounter = 3
        prefs.recordedRecordBaseName = "Interview"
        prefs.activeRecordId = 17
        prefs.recordAuthorName = "Author"
        val counter = prefs.recordCounter
        resetRecordingSessionAfterProcessStart(prefs)
        assertEquals(-1L, prefs.recordedRecordId)
        assertEquals(0, prefs.recordedRecordPartCounter)
        assertNull(prefs.recordedRecordBaseName)
        assertEquals(17L, prefs.activeRecordId)
        assertEquals(counter, prefs.recordCounter)
        assertEquals("Author", prefs.recordAuthorName)
        // Re-reading preferences in the same process must preserve a subsequent live session.
        prefs.recordedRecordId = 43
        assertEquals(43L, PrefsV2Impl(ApplicationProvider.getApplicationContext()).recordedRecordId)
    }
}
