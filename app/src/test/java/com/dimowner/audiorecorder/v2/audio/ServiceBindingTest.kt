package com.dimowner.audiorecorder.v2.audio

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import io.mockk.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ServiceBindingTest {
    private val context = mockk<Application>(relaxed = true)
    private val registrations = mutableListOf<ServiceConnection>()
    private val name = ComponentName("test", "Service")
    private val service = Any()
    init { every { context.bindService(any(), capture(registrations), any<Int>()) } returns true }

    @Test fun closingBeforeTheCallbackUnbindsAndRejectsLateDelivery() {
        var connected = 0
        val binding = ServiceBinding(context, Intent(), { service }, { connected++ })
        binding.bind(); binding.bind()
        assertEquals(1, registrations.size)
        binding.close(); binding.close()
        registrations.single().onServiceConnected(name, Binder())
        verify(exactly = 1) { context.unbindService(registrations.single()) }
        assertEquals(0, connected)
        assertNull(binding.service)
    }
    @Test fun deadRegistrationIsReplacedAndOldCallbacksCannotPublish() {
        var connected = 0
        val binding = ServiceBinding(context, Intent(), { service }, { connected++ })
        binding.bind()
        val first = registrations.single()
        first.onServiceConnected(name, Binder())
        first.onBindingDied(name)
        assertEquals(2, registrations.size)
        first.onServiceConnected(name, Binder())
        assertNull(binding.service)
        registrations.last().onServiceConnected(name, Binder())
        assertSame(service, binding.service)
        assertEquals(2, connected)
        binding.close()
        registrations.forEach { registration -> verify(exactly = 1) { context.unbindService(registration) } }
    }
    @Test fun rejectedBindingIsNotUnboundAndMayBeRetried() {
        every { context.bindService(any(), capture(registrations), any<Int>()) } returns false
        val binding = ServiceBinding(context, Intent(), { service })
        binding.bind(); binding.bind(); binding.close()
        assertEquals(2, registrations.size)
        verify(exactly = 0) { context.unbindService(any()) }
    }
}
