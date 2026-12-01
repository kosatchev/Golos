package com.dimowner.audiorecorder.v2.library

import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Independent readers/edits own independent leases, including overlapping operations on one ID. */
internal class ProcessingRecords {
    private val counts = ConcurrentHashMap<Long, Int>()
    val ids: Set<Long> get() = counts.keys

    fun acquire(id: Long): Closeable {
        counts.compute(id) { _, count -> (count ?: 0) + 1 }
        val closed = AtomicBoolean()
        return Closeable {
            if (closed.compareAndSet(false, true)) counts.computeIfPresent(id) { _, count ->
                (count - 1).takeIf { it > 0 }
            }
        }
    }
}

data class WaveformSource(val recordId: Long, val path: String, val audioPath: String,
    val duration: Long, val size: Long, val sha256: String)
