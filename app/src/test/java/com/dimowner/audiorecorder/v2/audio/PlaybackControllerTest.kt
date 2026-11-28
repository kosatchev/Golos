package com.dimowner.audiorecorder.v2.audio

import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.audio.player.PlayerState
import com.dimowner.audiorecorder.exception.AppException
import io.mockk.*
import org.junit.Assert.*
import org.junit.Test

class PlaybackControllerTest {
    @Test fun engineCallbacksAreTheSourceOfTransportStateAndErrors() {
        val engine = mockk<PlayerContractNew.Player>(relaxed = true)
        val callback = slot<PlayerContractNew.PlayerCallback>()
        every { engine.getPlaybackSpeed() } returns 1f
        every { engine.addPlayerCallback(capture(callback)) } just Runs
        val player = PlaybackController(engine)
        player.play("content://audio/one")
        assertEquals(PlayerState.STOPPED, player.snapshot.value.status)
        callback.captured.onStartPlay()
        callback.captured.onPlayProgress(2500)
        assertEquals(PlayerState.PLAYING, player.snapshot.value.status)
        assertEquals(2500L, player.snapshot.value.position)
        callback.captured.onPausePlay()
        assertEquals(PlayerState.PAUSED, player.snapshot.value.status)
        val error = mockk<AppException>()
        callback.captured.onError(error)
        assertSame(error, player.snapshot.value.error)
        assertEquals(PlayerState.STOPPED, player.snapshot.value.status)
        player.play("content://audio/two")
        assertNull(player.snapshot.value.error)
        assertEquals("content://audio/two", player.snapshot.value.path)
        player.release()
        verify(exactly = 1) { engine.removePlayerCallback(callback.captured) }
        verify(exactly = 1) { engine.release() }
    }
}
