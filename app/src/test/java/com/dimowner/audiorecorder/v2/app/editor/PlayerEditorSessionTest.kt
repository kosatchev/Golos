package com.dimowner.audiorecorder.v2.app.editor

import android.app.Application
import com.dimowner.audiorecorder.v2.transcription.TranscriptInteractionSnapshot
import com.dimowner.audiorecorder.v2.transcription.TranscriptInteractionState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PlayerEditorSessionTest {
    @Test fun zeroBoundaryAndAllSearchStateSurviveTheNavigationBundle() {
        val text = TranscriptInteractionSnapshot(true, "проверка ё", true, true, 4)
        val session = PlayerEditorSession(23, "content://provider/opaque", 5000, 3400, 0, 2200, true, transcript = text)
        val restored = PlayerEditorSession.fromBundle(session.toBundle())!!
        assertEquals(session, restored)
        val bounds = restored.interval("content://provider/moved", 5000)!!
        assertEquals(0L, bounds.a); assertEquals(2200L, bounds.b); assertTrue(bounds.repeat)
        assertEquals("content://provider/moved", bounds.path)
        val interaction = TranscriptInteractionState(TranscriptInteractionSnapshot.fromBundle(text.toBundle()))
        assertEquals(text, interaction.snapshot())
        interaction.active = 2; interaction.query = "другое"
        assertEquals(2, interaction.snapshot().activeMatch)
        assertEquals("другое", interaction.snapshot().query)
    }
    @Test fun absentMarkersRemainAbsentAndStaleDurationDoesNotApplyOldBounds() {
        val session = PlayerEditorSession(4, "file.wav", 1000, 600)
        val restored = PlayerEditorSession.fromBundle(session.toBundle())!!
        assertNull(restored.a); assertNull(restored.b)
        assertFalse(restored.interval("file.wav", 1000)!!.hasMarkers)
        assertNull(restored.interval("file.wav", 500))
        assertNull(session.copy(a = 700, b = 400).interval("file.wav", 1000))
    }
}
