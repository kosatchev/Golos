package com.dimowner.audiorecorder.v2.audio

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.audio.player.AudioPlaybackService
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.editing.WaveFile
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import io.mockk.*
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class QueuePlaybackTest {
    @get:Rule val temp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun reset() { Dispatchers.resetMain() }
    private inner class Fixture : AutoCloseable {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        val prefs = mockk<PrefsV2>(relaxed = true) { every { recordedRecordId } returns -1L }
        val library = LibraryRepository(app, db, prefs)
        val directory = temp.newFolder()
        fun record(name: String): RecordEntity {
            val file = File(directory, "$name.wav")
            RandomAccessFile(file, "rw").use { out ->
                WaveFile.header(out, WaveFile.pcmFormat(8000, 1), 16000); out.write(ByteArray(16000))
            }
            val row = RecordEntity(name = name, path = file.path, duration = 1000, created = 1, added = 1,
                removed = Long.MAX_VALUE, format = "wav", size = file.length(), sampleRate = 8000,
                channelCount = 1, bitrate = 0, isBookmarked = false, isWaveformProcessed = false,
                isMovedToRecycle = false, amps = intArrayOf())
            return row.copy(id = db.recordDao().insertRecord(row))
        }
        val row = record("queued")
        val engine = mockk<PlayerContractNew.Player>(relaxed = true)
        val callbacks = mutableListOf<PlayerContractNew.PlayerCallback>()
        val played = mutableListOf<String>()
        val player: PlaybackController
        val service: AudioPlaybackService
        init {
            every { engine.addPlayerCallback(any()) } answers { callbacks += firstArg<PlayerContractNew.PlayerCallback>(); Unit }
            every { engine.play(capture(played)) } just Runs
            player = PlaybackController(engine)
            player.installQueue(listOf(PlaybackQueueItem(99, "previous.wav", "Previous", 1000), row.item()))
            service = Robolectric.buildService(AudioPlaybackService::class.java).get()
            service.audioPlayer = player; service.prefs = prefs; service.library = library; service.queueDispatcher = dispatcher
            AudioPlaybackService::class.java.getDeclaredMethod("setupPlayerCallbacks").apply { isAccessible = true }.invoke(service)
        }
        fun advance() = callbacks.last().onCompletePlay()
        override fun close() { service.onDestroy(); player.release(); db.close() }
    }
    private fun RecordEntity.item() = PlaybackQueueItem(id, path, name, duration)

    @Test fun queueResolvesRenamedFileAndUpdatesMetadataWithoutLosingItsOrder() = runTest {
        Fixture().use { f ->
            assertTrue(f.library.renameRecord(f.row.id, "renamed"))
            val actual = requireNotNull(f.db.recordDao().getRecordById(f.row.id))
            assertFalse(File(f.row.path).exists()); assertTrue(File(actual.path).isFile)
            assertTrue(f.advance()); runCurrent()
            assertEquals(listOf(actual.path), f.played)
            assertEquals(listOf(99L, f.row.id), f.player.queue.value.items.map { it.id })
            assertEquals(actual.item(), f.player.queue.value.current)
            assertEquals("2/2", f.player.queue.value.counter)
        }
    }
    @Test fun unchangedQueuePlaysTheExistingFile() = runTest {
        Fixture().use { f -> assertTrue(f.advance()); runCurrent(); assertEquals(listOf(f.row.path), f.played) }
    }
    @Test fun unavailableQueueItemsAreSkippedUsingTheCapturedOrder() = runTest {
        for (kind in listOf("recycled", "deleted", "missing")) Fixture().use { f ->
            val last = f.record("available")
            f.player.installQueue(f.player.queue.value.items + last.item())
            when (kind) {
                "recycled" -> f.db.recordDao().updateRecord(f.row.copy(isMovedToRecycle = true))
                "deleted" -> f.db.recordDao().deleteRecordById(f.row.id)
                else -> assertTrue(File(f.row.path).delete())
            }
            assertTrue(f.advance()); runCurrent()
            assertEquals(listOf(last.path), f.played)
            assertEquals("3/3", f.player.queue.value.counter)
        }
    }
    @Test fun queueStopsWhenNoRemainingFileIsAvailable() = runTest {
        Fixture().use { f ->
            assertTrue(File(f.row.path).delete()); assertTrue(f.advance()); runCurrent()
            assertTrue(f.played.isEmpty()); assertTrue(f.player.queue.value.items.isEmpty())
            verify(atLeast = 1) { f.engine.stop() }
        }
    }
    @Test fun lateResolutionCannotRestartPlaybackAfterStopOrQueueReplacement() = runTest {
        for (replace in listOf(false, true)) Fixture().use { f ->
            val result = CompletableDeferred<PlaybackQueueItem?>()
            val resolver = mockk<LibraryRepository>()
            coEvery { resolver.playbackQueueItem(f.row.id) } coAnswers { withContext(NonCancellable) { result.await() } }
            f.service.library = resolver
            assertTrue(f.advance()); runCurrent()
            if (replace) f.player.installQueue(listOf(PlaybackQueueItem(777, "new.wav", "New", 1000)))
            else f.service.stop()
            result.complete(f.row.item()); runCurrent()
            assertTrue(f.played.isEmpty())
            if (replace) assertEquals(777L, f.player.queue.value.current?.id)
        }
    }
    @Test fun staleServiceStartCannotStopAQueueLookupThatAlreadyOwnsTheForeground() = runTest {
        Fixture().use { f ->
            val result = CompletableDeferred<PlaybackQueueItem?>()
            val resolver = mockk<LibraryRepository>()
            coEvery { resolver.playbackQueueItem(f.row.id) } coAnswers { result.await() }
            f.service.library = resolver
            assertTrue(f.advance()); runCurrent()
            val shadow = org.robolectric.Shadows.shadowOf(f.service)
            assertTrue(shadow.isLastForegroundNotificationAttached)
            assertFalse(shadow.isStoppedBySelf)
            AudioPlaybackService.startServiceForeground(f.app, "Obsolete", "obsolete.wav", 1000, "obsolete-request")
            val stale = requireNotNull(org.robolectric.Shadows.shadowOf(f.app).nextStartedService)
            f.service.onStartCommand(stale, 0, 2)
            assertFalse("Reject only the stale command; keep the current foreground lookup", shadow.isStoppedBySelf)
            assertFalse(shadow.isForegroundStopped)
            result.complete(f.row.item()); runCurrent()
            assertEquals(listOf(f.row.path), f.played)
        }
    }

}
