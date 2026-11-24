package com.dimowner.audiorecorder.v2.audio

import android.content.Context
import android.os.PowerManager
import java.io.Closeable

/** Capture has a platform audio wake lock; closing the file and saving its metadata do not. */
internal fun recordingFinalizationLease(context: Context): Closeable {
    val lock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AudioRecorder:recording-finalization")
        .apply {
            setReferenceCounted(false)
            acquire(10 * 60_000L)
        }
    return Closeable { if (lock.isHeld) lock.release() }
}
