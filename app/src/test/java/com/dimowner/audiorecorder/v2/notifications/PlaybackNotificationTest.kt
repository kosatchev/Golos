package com.dimowner.audiorecorder.v2.notifications

import android.app.Application
import android.app.Notification
import android.content.Context
import android.os.Parcelable
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import com.dimowner.audiorecorder.audio.player.AudioPlaybackService
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.v2.app.AppLaunchViewModel
import com.dimowner.audiorecorder.v2.audio.PlaybackController
import com.dimowner.audiorecorder.v2.audio.PlaybackQueueItem
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PlaybackNotificationTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun reset() { Dispatchers.resetMain() }
    private inner class Fixture : AutoCloseable {
        val engine = mockk<PlayerContractNew.Player>(relaxed = true) { every { getPlaybackSpeed() } returns 1f }
        val player = PlaybackController(engine)
        val prefs = mockk<PrefsV2>(relaxed = true)
        val library = mockk<LibraryRepository>(relaxed = true)
        val metadata = slot<MediaMetadataCompat>()
        val service = Robolectric.buildService(AudioPlaybackService::class.java).get()
        val tracks = listOf(PlaybackQueueItem(1, "one.wav", "One", 1000), PlaybackQueueItem(2, "two.wav", "Two", 2000))
        init {
            service.audioPlayer = player; service.prefs = prefs; service.library = library; service.queueDispatcher = dispatcher
            for (method in listOf("createNotificationChannel", "setupPlayerCallbacks", "setupMediaSession"))
                AudioPlaybackService::class.java.getDeclaredMethod(method).apply { isAccessible = true }.invoke(service)
            // Robolectric's platform MediaController shadow does not bridge metadata from its session.
            // Capture the real compat publication boundary and still call the Android implementation.
            val field = AudioPlaybackService::class.java.getDeclaredField("mediaSession").apply { isAccessible = true }
            val spy = spyk(field.get(service) as MediaSessionCompat)
            every { spy.setMetadata(capture(metadata)) } answers { callOriginal() }
            field.set(service, spy)
        }
        val notification: Notification get() = shadowOf(service).lastForegroundNotification
        val session get() = AudioPlaybackService::class.java.getDeclaredField("mediaSession").apply { isAccessible = true }.get(service) as MediaSessionCompat
        fun play(queued: Boolean) {
            if (queued) player.installQueue(tracks)
            service.play("one.wav", "One", 1000)
        }
        override fun close() { service.onDestroy(); player.release() }
    }
    @Test fun queueNotificationExposesSkipActionsCountAndTheSystemMediaSession() {
        Fixture().use { f ->
            f.play(true)
            assertEquals(4, f.notification.actions.size)
            assertEquals("1/2 · One", f.notification.extras.getString(Notification.EXTRA_TITLE))
            assertNotNull(f.notification.extras.getParcelable<Parcelable>(Notification.EXTRA_MEDIA_SESSION))
            assertEquals(AppLaunchViewModel.SHOW_QUEUE, shadowOf(f.notification.contentIntent).savedIntent.action)
            assertEquals(1L, f.metadata.captured.getLong(MediaMetadataCompat.METADATA_KEY_TRACK_NUMBER))
            assertEquals(2L, f.metadata.captured.getLong(MediaMetadataCompat.METADATA_KEY_NUM_TRACKS))
            assertTrue(requireNotNull(f.session.controller.playbackState).actions and PlaybackStateCompat.ACTION_SKIP_TO_NEXT != 0L)
        }
    }
    @Test fun singlePlaybackNotificationOpensThePlayerAndHasNoQueueActions() {
        Fixture().use { f ->
            f.play(false)
            assertEquals(2, f.notification.actions.size)
            assertEquals("One", f.notification.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(AppLaunchViewModel.SHOW_PLAYER, shadowOf(f.notification.contentIntent).savedIntent.action)
            assertEquals(0L, requireNotNull(f.session.controller.playbackState).actions and PlaybackStateCompat.ACTION_SKIP_TO_NEXT)
        }
    }
    @Test fun nextNotificationActionUsesTheOwnedQueueTransition() = runTest {
        Fixture().use { f ->
            f.play(true)
            coEvery { f.library.playbackQueueItem(2) } returns f.tracks[1]
            val command = shadowOf(f.notification.actions[2].actionIntent).savedIntent
            f.service.onStartCommand(command, 0, 1)
            runCurrent()
            verify { f.engine.play("two.wav") }
            assertEquals(2L, f.player.queue.value.current?.id)
            assertEquals("2/2 · Two", f.notification.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(2L, f.metadata.captured.getLong(MediaMetadataCompat.METADATA_KEY_TRACK_NUMBER))
        }
    }
    @Test fun systemPlayDuringAnEndedQueueTransitionKeepsThePendingStart() = runTest {
        Fixture().use { f ->
            f.play(true)
            val command = shadowOf(f.notification.actions[2].actionIntent).savedIntent
            coEvery { f.library.playbackQueueItem(2) } returns f.tracks[1]
            f.service.onStartCommand(command, 0, 1)
            // The engine has ended; the queued service job has not yet reached its IO lookup.
            f.service.mediaCallbacks().onPlay()
            runCurrent()
            coVerify(exactly = 1) { f.library.playbackQueueItem(2) }
            verify(exactly = 1) { f.engine.play("two.wav") }
            assertEquals(2L, f.player.queue.value.current?.id)
        }
    }

    @Test fun explicitSystemPauseStillRevokesThePendingQueueStart() = runTest {
        Fixture().use { f ->
            f.play(true)
            f.service.onStartCommand(shadowOf(f.notification.actions[2].actionIntent).savedIntent, 0, 1)
            f.service.mediaCallbacks().onPause()
            runCurrent()
            coVerify(exactly = 0) { f.library.playbackQueueItem(any()) }
            verify(exactly = 0) { f.engine.play("two.wav") }
        }
    }

}
