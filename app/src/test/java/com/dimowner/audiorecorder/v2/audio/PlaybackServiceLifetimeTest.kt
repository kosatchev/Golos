package com.dimowner.audiorecorder.v2.audio

import android.app.Application
import com.dimowner.audiorecorder.audio.player.AudioPlaybackService
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import io.mockk.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PlaybackServiceLifetimeTest {
    @Test fun eachServiceRegistersOnceAndReleasesItsSingletonSubscription() {
        val callbacks = mutableListOf<PlayerContractNew.PlayerCallback>()
        val engine = mockk<PlayerContractNew.Player>(relaxed = true)
        every { engine.addPlayerCallback(any()) } answers { callbacks.add(firstArg()); Unit }
        every { engine.removePlayerCallback(any()) } answers { callbacks.remove(firstArg()) }
        repeat(3) {
            val service = Robolectric.buildService(AudioPlaybackService::class.java).get()
            service.audioPlayer = engine
            val register = AudioPlaybackService::class.java.getDeclaredMethod("setupPlayerCallbacks").apply { isAccessible = true }
            register.invoke(service); register.invoke(service)
            assertEquals(1, callbacks.size)
            service.onDestroy()
            assertTrue(callbacks.isEmpty())
        }
    }
}
