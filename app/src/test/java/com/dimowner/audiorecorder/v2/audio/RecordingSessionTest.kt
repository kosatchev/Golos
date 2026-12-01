package com.dimowner.audiorecorder.v2.audio

import org.junit.Assert.*
import org.junit.Test

class RecordingSessionTest {
    @Test fun sessionOwnsStartupPauseAndFinalizationUntilItCompletes() {
        val sessions = RecordingSessions()
        val first = requireNotNull(sessions.begin())
        assertNull(sessions.begin())
        sessions.attach(first.id, 42)
        sessions.phase(first.id, RecordingPhase.PAUSED)
        sessions.phase(first.id, RecordingPhase.FINALIZING)
        assertFalse(sessions.phase(first.id, RecordingPhase.RECORDING))
        assertNull(sessions.begin())
        assertEquals(42L, sessions.current()!!.recordId)
        assertTrue(sessions.finish(first.id))
        val second = requireNotNull(sessions.begin())
        assertNotEquals(first.id, second.id)
        assertFalse(sessions.finish(first.id))
        sessions.phase(first.id, RecordingPhase.FINALIZING)
        assertEquals(second, sessions.current())
    }

    @Test fun stopDuringPartFinalizationPreventsAutomaticRollover() {
        val sessions = RecordingSessions()
        val first = requireNotNull(sessions.begin())
        sessions.phase(first.id, RecordingPhase.FINALIZING)
        sessions.requestStop()
        assertNull(sessions.nextPart(first.id))
        assertEquals(first.id, sessions.current()!!.id)
    }

    @Test fun automaticRolloverRetainsOwnershipAndRejectsPreviousPartEvents() {
        val sessions = RecordingSessions()
        val first = requireNotNull(sessions.begin())
        sessions.phase(first.id, RecordingPhase.FINALIZING)
        val next = requireNotNull(sessions.nextPart(first.id))
        assertNull(sessions.begin())
        assertFalse(sessions.finish(first.id))
        assertEquals(next, sessions.current())
    }
}
