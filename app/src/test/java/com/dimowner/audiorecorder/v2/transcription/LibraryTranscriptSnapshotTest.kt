package com.dimowner.audiorecorder.v2.transcription

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import io.mockk.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LibraryTranscriptSnapshotTest {
    @Test fun concurrentReplacementCannotMixTextAndTokenSnapshots() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val id = db.recordDao().insertRecord(RecordEntity(name = "Snapshot test", duration = 2000,
                created = 1, added = 1, removed = Long.MAX_VALUE, path = "content://snapshot-test-owned/audio.wav",
                format = "wav", size = 100, sampleRate = 16000, channelCount = 1, bitrate = 0,
                isBookmarked = false, isWaveformProcessed = false, isMovedToRecycle = false, amps = intArrayOf()))
            fun write(text: String, start: Long) = db.runInTransaction {
                db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = text, audioDurationMs = 2000))
                db.transcriptDao().deleteTokens(id)
                db.transcriptDao().insertTokens(listOf(SpeechToken(1, "▁" + text, start, start + 100)).rows(id))
            }
            write("старый", 100)
            val attempted = CountDownLatch(1)
            var writer: Future<*>? = null
            val actual = db.transcriptDao()
            val reader = spyk(actual)
            every { reader.get(id) } answers {
                assertTrue("Text belongs to the outer read transaction", db.inTransaction())
                val row = actual.get(id)
                writer = executor.submit { attempted.countDown(); write("новый", 1100) }
                assertTrue(attempted.await(5, TimeUnit.SECONDS))
                row
            }
            every { reader.tokenRows(id) } answers {
                assertTrue("Tokens belong to the same outer read transaction", db.inTransaction())
                actual.tokenRows(id)
            }
            val database = mockk<AppDatabase>()
            every { database.transcriptDao() } returns reader
            every { database.runInTransaction(any<Callable<TimedTranscript?>>()) } answers {
                db.runInTransaction(firstArg<Callable<TimedTranscript?>>())
            }
            assertEquals(listOf(LibraryTranscriptMatch(100)), LibraryTranscriptSearch(database).matches(id, "старый"))
            requireNotNull(writer).get(5, TimeUnit.SECONDS)
            assertTrue(LibraryTranscriptSearch(db).matches(id, "старый").isEmpty())
            assertEquals(listOf(LibraryTranscriptMatch(1100)), LibraryTranscriptSearch(db).matches(id, "новый"))
        } finally { executor.shutdownNow(); db.close() }
    }
}
