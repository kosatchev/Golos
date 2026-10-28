package com.dimowner.audiorecorder.v2.audio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import java.lang.ref.WeakReference

/** Owns one Android registration, including the interval before its first Binder callback. */
internal class ServiceBinding<T : Any>(
    private val context: Context,
    private val intent: Intent,
    private val resolve: (IBinder) -> T?,
    private val connected: (T) -> Unit = {},
    private val disconnected: (T?) -> Unit = {},
) : AutoCloseable {
    private var current: Registration? = null
    private var reference: WeakReference<T>? = null
    private var closed = false
    val service: T? get() = reference?.get()

    private inner class Registration : ServiceConnection {
        var returned = false
        var accepted = false
        var unbound = false
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (closed || current !== this) return
            val value = resolve(binder) ?: run { release(); return }
            if (service === value) return
            reference = WeakReference(value)
            connected(value)
        }
        override fun onServiceDisconnected(name: ComponentName) {
            if (current === this && !closed) clearService()
        }
        override fun onBindingDied(name: ComponentName) {
            if (current !== this || closed) return
            release()
            bind()
        }
        override fun onNullBinding(name: ComponentName) {
            if (current === this && !closed) release()
        }
    }

    fun bind() {
        if (closed || current != null) return
        val registration = Registration()
        current = registration
        try {
            registration.accepted = context.bindService(intent, registration, Context.BIND_AUTO_CREATE)
        } catch (failure: RuntimeException) {
            if (current === registration) current = null
            throw failure
        } finally {
            registration.returned = true
        }
        if (!registration.accepted && current === registration) current = null
        // close() can be called reentrantly from an immediate test/provider callback.
        if (current !== registration) detach(registration)
    }

    private fun clearService() {
        val previous = service
        reference = null
        disconnected(previous)
    }
    private fun detach(registration: Registration) {
        if (!registration.returned || !registration.accepted || registration.unbound) return
        registration.unbound = true
        context.unbindService(registration)
    }
    private fun release() {
        val previous = current
        current = null
        clearService()
        if (previous != null) detach(previous)
    }
    override fun close() {
        if (closed) return
        closed = true
        release()
    }
}
