package com.dimowner.audiorecorder.v2.editing

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class EditCancellationTest {
    @Test fun pendingStartCanBeCancelledWithoutStartingAService() {
        val status = AudioEditStatus()
        val operation = requireNotNull(status.begin())
        assertNull(status.begin())
        status.cancel()
        assertEquals(AudioEditPhase.CANCELLING, status.state.value.phase)
        assertThrows(CancellationException::class.java) { operation.check() }
    }
    @Test fun aCommittedOperationCannotBeRelabelledAsCancelled() {
        val status = AudioEditStatus()
        requireNotNull(status.begin()).commit()
        status.finishing(); status.cancel()
        assertEquals(AudioEditPhase.FINISHING, status.state.value.phase)
    }
}
