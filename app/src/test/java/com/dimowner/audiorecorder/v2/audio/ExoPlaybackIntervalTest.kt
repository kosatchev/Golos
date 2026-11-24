package com.dimowner.audiorecorder.v2.audio

import android.app.Application
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.audio.player.ExoAudioPlayer
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import io.mockk.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ExoPlaybackIntervalTest {
    private val exo = mockk<ExoPlayer>(relaxed = true)
    private val callback = mockk<PlayerContractNew.PlayerCallback>(relaxed = true)
    private val listener = slot<Player.Listener>()
    private val item = slot<MediaItem>()
    private lateinit var player: ExoAudioPlayer
    private var position = 0L
    private var ready = false
    @Before fun setup() {
        every { exo.currentPosition } answers { position }
        every { exo.duration } returns 2000L
        every { exo.playWhenReady } answers { ready }
        every { exo.playWhenReady = any() } answers { ready = firstArg() }
        every { exo.pause() } answers { ready = false }
        every { exo.play() } answers { ready = true }
        every { exo.addListener(capture(listener)) } just Runs
        every { exo.setMediaItem(capture(item), any<Long>()) } answers { position = secondArg() }
        every { exo.seekTo(any<Long>()) } answers { position = firstArg() }
        player = ExoAudioPlayer(ApplicationProvider.getApplicationContext(), mockk(relaxed = true)) { exo }
        player.addPlayerCallback(callback)
    }
    @After fun cleanup() { player.release(); shadowOf(Looper.getMainLooper()).idle() }
    private fun loaded() { shadowOf(Looper.getMainLooper()).idle(); listener.captured.onPlaybackStateChanged(Player.STATE_READY) }
    @Test fun boundsAreNativeMedia3ClippingAndCallbacksRemainAbsolute() {
        player.setPlaybackInterval(PlaybackInterval("test.wav", 6000, 1000, 3000, true))
        player.seek(1500); player.play("test.wav"); loaded()
        assertEquals(1000L, item.captured.clippingConfiguration.startPositionMs)
        assertEquals(3000L, item.captured.clippingConfiguration.endPositionMs)
        assertEquals(500L, position)
        verify { exo.repeatMode = Player.REPEAT_MODE_ONE }
        position = 750
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        verify(atLeast = 1) { callback.onPlayProgress(match { it >= 1750 }) }
        player.pause()
        assertEquals(1750L, player.getPauseTime())
        player.seek(2500)
        assertEquals(1500L, position)
        player.stop()
        assertEquals(1000L, player.getPauseTime())
    }
    @Test fun nativeRepeatResetsTheMonotonicProgressAnchor() {
        player.setPlaybackInterval(PlaybackInterval("test.wav", 6000, 1000, 3000, true))
        player.play("test.wav"); loaded()
        position = 1900
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        clearMocks(callback, answers = false)
        position = 20
        listener.captured.onPositionDiscontinuity(mockk(relaxed = true), mockk(relaxed = true), Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        verify(atLeast = 1) { callback.onPlayProgress(match { it in 1020..1200 }) }
    }
    @Test fun resetWhilePlayingRestoresFullFileAndPreservesPlayback() {
        val bounds = PlaybackInterval("test.wav", 6000, 1000, 3000, true)
        player.setPlaybackInterval(bounds); player.play("test.wav"); loaded()
        position = 500
        player.setPlaybackInterval(bounds.reset())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0L, item.captured.clippingConfiguration.startPositionMs)
        assertEquals(androidx.media3.common.C.TIME_END_OF_SOURCE, item.captured.clippingConfiguration.endPositionMs)
        assertEquals(1500L, position)
        assertTrue(ready)
        verify { exo.repeatMode = Player.REPEAT_MODE_ONE }
    }
    @Test fun switchingSourcesCannotReuseThePreviousMarkersOrStartPosition() {
        player.setPlaybackInterval(PlaybackInterval("first.wav", 6000, 1000, 3000, true))
        player.play("first.wav"); loaded(); player.stop()
        player.setPlaybackInterval(PlaybackInterval("second.wav", 6000))
        player.seek(0); player.play("second.wav"); loaded()
        assertEquals(0L, position)
        assertFalse(player.getPlaybackInterval()!!.hasMarkers)
        verify { exo.repeatMode = Player.REPEAT_MODE_OFF }
    }
}
