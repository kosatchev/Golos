package com.dimowner.audiorecorder.v2.audio

import android.app.Application
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.audio.player.AudioPlaybackService
import com.dimowner.audiorecorder.audio.player.ExoAudioPlayer
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import io.mockk.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PlaybackServiceLifetimeTest {
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    private fun assertPreparingPlaybackEnds(removeTask: Boolean) {
        val native = mockk<ExoPlayer>(relaxed = true)
        val listener = slot<Player.Listener>()
        var ready = false
        every { native.addListener(capture(listener)) } just Runs
        every { native.playWhenReady = any() } answers { ready = firstArg() }
        every { native.playWhenReady } answers { ready }
        every { native.playbackSuppressionReason } returns Player.PLAYBACK_SUPPRESSION_REASON_NONE
        val engine = ExoAudioPlayer(ApplicationProvider.getApplicationContext(), mockk(relaxed = true)) { native }
        val service = Robolectric.buildService(AudioPlaybackService::class.java).get()
        service.audioPlayer = PlaybackController(engine)
        try {
            engine.play("preparing.wav")
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(engine.isPlaying())
            assertFalse(engine.isPaused())
            if (removeTask) service.onTaskRemoved(null)
            service.onDestroy()
            listener.captured.onPlaybackStateChanged(Player.STATE_READY)
            assertFalse("Destroyed service must not leave a pending playback start", engine.isPlaying())
            verify(atLeast = 1) { native.stop() }
        } finally { engine.release(); shadowOf(Looper.getMainLooper()).idle() }
    }

    @Test fun removingTaskCancelsPreparingPlayback() = assertPreparingPlaybackEnds(removeTask = true)
    @Test fun destroyingServiceCancelsPreparingPlayback() = assertPreparingPlaybackEnds(removeTask = false)

    @Test fun eachServiceRegistersOnceAndReleasesItsSingletonSubscription() {
        val callbacks = mutableListOf<PlayerContractNew.PlayerCallback>()
        val engine = mockk<PlayerContractNew.Player>(relaxed = true)
        every { engine.addPlayerCallback(any()) } answers { callbacks.add(firstArg()); Unit }
        every { engine.removePlayerCallback(any()) } answers { callbacks.remove(firstArg()) }
        val controller = PlaybackController(engine)
        repeat(3) {
            val service = Robolectric.buildService(AudioPlaybackService::class.java).get()
            service.audioPlayer = controller
            val register = AudioPlaybackService::class.java.getDeclaredMethod("setupPlayerCallbacks").apply { isAccessible = true }
            register.invoke(service); register.invoke(service)
            assertEquals(2, callbacks.size) // One facade observer and one service observer.
            service.onDestroy()
            assertEquals(1, callbacks.size)
        }
        controller.release()
        assertTrue(callbacks.isEmpty())
    }
}
