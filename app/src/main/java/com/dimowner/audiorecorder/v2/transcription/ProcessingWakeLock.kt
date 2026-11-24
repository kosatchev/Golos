package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Held only while processing a file, with a timeout even if cleanup cannot execute. */
@Singleton
class ProcessingWakeLock @Inject constructor(@ApplicationContext context: Context) {
    private val lock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AudioRecorder:transcription")
        .apply { setReferenceCounted(false) }
    private var renewedAt = 0L
    fun acquire() {
        lock.acquire(30 * 60_000L)
        renewedAt = SystemClock.elapsedRealtime()
    }
    fun renew() {
        if (SystemClock.elapsedRealtime() - renewedAt >= 5 * 60_000L) acquire()
    }
    fun release() { if (lock.isHeld) lock.release() }
}
