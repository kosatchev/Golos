package com.dimowner.audiorecorder.v2.audio

import java.util.concurrent.atomic.AtomicLong
import com.dimowner.audiorecorder.v2.data.PrefsV2

/** Call once from Application.onCreate, before any service can own a recording in this process.
 * Unfinished audio stays in Room for recovery; persisted IDs cannot represent a live recorder. */
internal fun resetRecordingSessionAfterProcessStart(prefs: PrefsV2) {
    prefs.recordedRecordId = -1
    prefs.recordedRecordPartCounter = 0
    prefs.recordedRecordBaseName = null
}

internal enum class RecordingPhase { STARTING, RECORDING, PAUSED, FINALIZING }
internal data class RecordingSession(val id: Long, val recordId: Long = -1,
    val phase: RecordingPhase = RecordingPhase.STARTING, val stopRequested: Boolean = false)

/** Commands reserve a session before async startup. Terminal callbacks must name their owner. */
internal class RecordingSessions {
    private var session: RecordingSession? = null
    @Synchronized fun current(): RecordingSession? = session
    @Synchronized fun begin(): RecordingSession? {
        if (session != null) return null
        return RecordingSession(ids.incrementAndGet()).also { session = it }
    }
    @Synchronized fun attach(id: Long, recordId: Long) {
        if (session?.id == id) session = session!!.copy(recordId = recordId)
    }
    @Synchronized fun phase(id: Long, phase: RecordingPhase): Boolean {
        val current = session ?: return false
        if (current.id != id || current.phase == RecordingPhase.FINALIZING && phase != RecordingPhase.FINALIZING) return false
        session = current.copy(phase = phase)
        return true
    }
    @Synchronized fun requestStop() {
        session = session?.copy(phase = RecordingPhase.FINALIZING, stopRequested = true)
    }
    @Synchronized fun nextPart(id: Long): RecordingSession? {
        val current = session ?: return null
        if (current.id != id || current.phase != RecordingPhase.FINALIZING || current.stopRequested) return null
        return RecordingSession(ids.incrementAndGet()).also { session = it }
    }
    @Synchronized fun finish(id: Long, beforeRelease: () -> Unit = {}): Boolean {
        if (session?.id != id) return false
        try { beforeRelease() } finally { session = null }
        return true
    }
    companion object { private val ids = AtomicLong() }
}
