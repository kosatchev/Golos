package com.dimowner.audiorecorder.v2.audio

import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.audio.player.PlayerState
import com.dimowner.audiorecorder.exception.AppException
import io.mockk.*
import org.junit.Assert.*
import org.junit.Test

class PlaybackControllerTest {
    @Test fun relocatingTheCurrentAudioPreservesItsClockAndAnOwnedPendingQueueStep() {
        val engine = mockk<PlayerContractNew.Player>(relaxed = true)
        val callback = slot<PlayerContractNew.PlayerCallback>()
        every { engine.addPlayerCallback(capture(callback)) } just Runs
        val player = PlaybackController(engine)
        player.installQueue(listOf(PlaybackQueueItem(1, "one.wav", "One", 6000), PlaybackQueueItem(2, "two.wav", "Two", 6000)))
        player.play("one.wav"); callback.captured.onPlayProgress(2200)
        val next = requireNotNull(player.prepareQueueStep(1))
        player.relocateSource("one.wav", "renamed.wav", "Renamed")
        assertEquals("renamed.wav", player.snapshot.value.path)
        assertEquals("Renamed", player.snapshot.value.name)
        assertEquals(2200L, player.snapshot.value.position)
        verify { engine.relocateSource("one.wav", "renamed.wav") }
        assertTrue(player.startQueueItem(next, next.item) {})
        assertEquals(2L, player.queue.value.current?.id)
        player.release()
    }

    @Test fun renamingAnotherSourceDoesNotMoveTheCurrentPlayer() {
        val engine = mockk<PlayerContractNew.Player>(relaxed = true)
        val player = PlaybackController(engine)
        player.play("one.wav")
        val before = player.snapshot.value
        player.relocateSource("two.wav", "renamed.wav", "Renamed")
        assertEquals(before, player.snapshot.value)
        verify(exactly = 0) { engine.relocateSource(any(), any()) }
        player.release()
    }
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
    @Test fun queueRequestsRejectStaleResultsAndRefreshMetadataBeforePlaying() {
        val engine = mockk<PlayerContractNew.Player>(relaxed = true)
        val player = PlaybackController(engine)
        val items = (1L..3L).map { PlaybackQueueItem(it, "old$it.wav", "Track $it", 1000) }
        player.installQueue(items)
        val first = requireNotNull(player.prepareQueueStep(1))
        val second = requireNotNull(player.prepareQueueStep(1))
        assertEquals(2L, first.item.id); assertEquals(3L, second.item.id)
        assertEquals(0, player.queue.value.index) // Only committed starts move the visible counter.
        assertFalse(player.startQueueItem(first, first.item) { fail("Stale start") })
        val renamed = second.item.copy(path = "renamed.wav", name = "Renamed", duration = 2000)
        assertTrue(player.startQueueItem(second, renamed) { player.play(renamed.path) })
        assertEquals(renamed, player.queue.value.current)
        assertEquals("3/3", player.queue.value.counter)
        verify { engine.play("renamed.wav") }
        val previous = requireNotNull(player.prepareQueueStep(-1))
        player.pause()
        assertFalse(player.startQueueItem(previous, previous.item) { fail("Paused start") })
        player.release()
    }
    @Test fun cancellationAndNewTransportCommandsRevokeQueueOwnership() {
        for (command in listOf<(PlaybackController) -> Unit>({ it.stop() }, { it.unpause() }, { it.seek(10) },
            { it.prepareStart() }, { it.clearQueue() }, { it.installQueue(it.queue.value.items) })) {
            val player = PlaybackController(mockk(relaxed = true))
            player.installQueue(listOf(PlaybackQueueItem(1, "one.wav", "One", 1000), PlaybackQueueItem(2, "two.wav", "Two", 1000)))
            val request = requireNotNull(player.prepareQueueStep(1))
            command(player)
            assertNull(player.skipQueueItem(request))
            assertFalse(player.finishQueue(request))
            assertFalse(player.startQueueItem(request, request.item) { fail("Revoked start") })
            player.release()
        }
    }

    @Test fun cancellingQueueLookupAfterNaturalEndClearsTheOldPlayingSnapshot() {
        for (command in listOf<(PlaybackController) -> Unit>({ it.pause() }, { it.unpause() }, { it.seek(250) })) {
            val engine = mockk<PlayerContractNew.Player>(relaxed = true)
            val callback = slot<PlayerContractNew.PlayerCallback>()
            every { engine.addPlayerCallback(capture(callback)) } just Runs
            every { engine.stop() } answers { callback.captured.onStopPlay() }
            val player = PlaybackController(engine)
            player.installQueue(listOf(PlaybackQueueItem(1, "one.wav", "One", 1000), PlaybackQueueItem(2, "two.wav", "Two", 1000)))
            player.play("one.wav"); callback.captured.onStartPlay()
            // At natural completion the engine is stopped while the queue callback resolves the next ID.
            every { engine.isPlaying() } returns false
            every { engine.isPaused() } returns false
            val request = requireNotNull(player.prepareQueueStep(1))
            command(player)
            assertEquals(PlayerState.STOPPED, player.snapshot.value.status)
            assertEquals("1/2", player.queue.value.counter)
            assertFalse(player.startQueueItem(request, request.item) { fail("Cancelled ended-track lookup") })
            verify(exactly = 1) { engine.stop() }
            player.release()
        }
    }

    @Test fun detachingAnAudibleQueuePreservesTheFilePositionSpeedAndMarkers() {
        val engine = mockk<PlayerContractNew.Player>(relaxed = true)
        val callbacks = slot<PlayerContractNew.PlayerCallback>()
        every { engine.addPlayerCallback(capture(callbacks)) } just Runs
        every { engine.isPlaying() } returns true
        val player = PlaybackController(engine)
        player.installQueue(listOf(PlaybackQueueItem(1, "one.wav", "One", 1000), PlaybackQueueItem(2, "two.wav", "Two", 1000)))
        player.play("one.wav"); player.setPlaybackSpeed(1.5f); callbacks.captured.onPlayProgress(450)
        val bounds = PlaybackInterval("one.wav", 1000, a = 100, b = 900, repeat = true)
        every { engine.getPlaybackInterval() } returns bounds
        player.setPlaybackInterval(bounds)
        val before = player.snapshot.value
        clearMocks(engine, answers = false, recordedCalls = true)
        player.detachQueue()
        assertEquals(before, player.snapshot.value)
        assertTrue(player.queue.value.items.isEmpty())
        verify(exactly = 0) { engine.stop(); engine.play(any()); engine.seek(any()); engine.pause() }
        assertNull(player.prepareQueueStep(1))
        player.release()
    }
    @Test fun detachingDuringALookupRejectsLateResultsAndResumesTheInterruptedCurrentFile() {
        val engine = mockk<PlayerContractNew.Player>(relaxed = true)
        every { engine.isPlaying() } returns true
        val player = PlaybackController(engine)
        player.installQueue(listOf(PlaybackQueueItem(1, "one.wav", "One", 1000), PlaybackQueueItem(2, "two.wav", "Two", 1000)))
        val next = requireNotNull(player.prepareQueueStep(1))
        every { engine.isPlaying() } returns false
        every { engine.isPaused() } returns true
        player.detachQueue()
        verify(exactly = 1) { engine.unpause() }
        assertFalse(player.startQueueItem(next, next.item) { fail("Late queue result") })
        player.release()
    }
    @Test fun detachingPreservesTheInitialStartOfTheSelectedFileAsSinglePlayback() {
        val player = PlaybackController(mockk(relaxed = true))
        player.installQueue(listOf(PlaybackQueueItem(1, "one.wav", "One", 1000), PlaybackQueueItem(2, "two.wav", "Two", 1000)))
        val request = player.prepareStart()
        player.detachQueue()
        assertTrue(player.startIfCurrent(request) { player.play("one.wav") })
        assertTrue(player.queue.value.items.isEmpty())
        assertNull(player.prepareQueueStep(1))
        player.release()
    }
    @Test fun detachingAfterNaturalCompletionPublishesAStoppedSnapshot() {
        val engine = mockk<PlayerContractNew.Player>(relaxed = true)
        val callbacks = slot<PlayerContractNew.PlayerCallback>()
        every { engine.addPlayerCallback(capture(callbacks)) } just Runs
        every { engine.stop() } answers { callbacks.captured.onStopPlay() }
        val player = PlaybackController(engine)
        player.installQueue(listOf(PlaybackQueueItem(1, "one.wav", "One", 1000), PlaybackQueueItem(2, "two.wav", "Two", 1000)))
        player.play("one.wav"); callbacks.captured.onStartPlay()
        val request = requireNotNull(player.prepareQueueStep(1))
        player.detachQueue()
        assertEquals(PlayerState.STOPPED, player.snapshot.value.status)
        assertFalse(player.startQueueItem(request, request.item) { fail("Ended queue result") })
        player.release()
    }

    @Test fun repeatedPendingSkipRequestsKeepTheOriginalPlayIntentWhenOpeningSinglePlayback() {
        val engine = mockk<PlayerContractNew.Player>(relaxed = true)
        every { engine.isPlaying() } returns true
        val player = PlaybackController(engine)
        player.installQueue((1L..3L).map { PlaybackQueueItem(it, "$it.wav", "Track $it", 1000) })
        val first = requireNotNull(player.prepareQueueStep(1))
        every { engine.isPlaying() } returns false
        every { engine.isPaused() } returns true
        val second = requireNotNull(player.prepareQueueStep(1))
        assertEquals(3L, second.item.id)
        player.detachQueue()
        verify(exactly = 1) { engine.unpause() }
        assertFalse(player.startQueueItem(first, first.item) { fail("First stale skip") })
        assertFalse(player.startQueueItem(second, second.item) { fail("Second stale skip") })
        player.release()
    }

}
