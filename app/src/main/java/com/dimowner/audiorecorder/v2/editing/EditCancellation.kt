package com.dimowner.audiorecorder.v2.editing

import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger

/** Exactly one of cancellation and commit wins. A committed file operation must finish. */
class EditCancellation {
    private val state = AtomicInteger(0)
    fun cancel(): Boolean = state.compareAndSet(0, 1)
    fun check() { if (state.get() == 1) throw CancellationException() }
    fun commit() { if (!state.compareAndSet(0, 2)) { check(); error("Edit already committed") } }
}
