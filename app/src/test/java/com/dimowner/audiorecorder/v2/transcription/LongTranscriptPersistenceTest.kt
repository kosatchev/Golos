package com.dimowner.audiorecorder.v2.transcription

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LongTranscriptPersistenceTest {
    private lateinit var database: AppDatabase
    private lateinit var dao: TranscriptDao
    private var id = 0L
    private val hash = "a".repeat(64)
    @Before fun setup() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        database = Room.inMemoryDatabaseBuilder(application, AppDatabase::class.java).allowMainThreadQueries().build()
        dao = database.transcriptDao()
        id = database.recordDao().insertRecord(RecordEntity(name = "Long meeting", duration = 30_000_000,
            created = 1, added = 1, removed = Long.MAX_VALUE, path = "/long-transcript.wav", format = "wav",
            size = 1, sampleRate = 16000, channelCount = 1, bitrate = 0, isBookmarked = false,
            isWaveformProcessed = false, isMovedToRecycle = false, amps = intArrayOf()))
    }
    @After fun close() { database.close() }
    private fun metadata(text: String) = TimedTranscript(text = text, sourceHash = hash, durationMs = 30_000_000,
        engineId = "test", completedSamples = 16000, tokens = emptyList()).metadataJson()

    @Test fun anExistingOversizedCheckpointIsReadableThroughEveryQuery() = runBlocking {
        val text = "Слово ".repeat(110_000)
        val alignment = metadata(text)
        // These are the original v8 columns, not a new storage format or a truncated preview.
        dao.save(Transcript(id))
        dao.start(id, hash, "test")
        dao.checkpoint(id, text, 16000, 25)
        dao.alignment(id, alignment)
        val running = dao.get(id)!!
        assertEquals(text, running.text)
        assertEquals(alignment, running.alignmentJson)
        assertEquals(running, dao.pending().single())
        assertEquals(running, dao.observe(id).first())
        dao.complete(id, text)
        val finished = dao.finished().single()
        assertEquals(text, finished.text)
        assertEquals(alignment, finished.alignmentJson)
        assertEquals(Transcript.DONE, finished.state)
        assertTrue(dao.pending().isEmpty())
    }

    @Test fun oneColumnCanExceedCursorWindowAndSplitMultibyteCharactersAndNuls() {
        val text = "Слово😀\u0000".repeat(180_000)
        dao.save(Transcript(id, state = Transcript.DONE, text = text))
        assertEquals(text, dao.get(id)!!.text)
        assertEquals("", dao.get(id)!!.alignmentJson)
        dao.update(dao.get(id)!!.copy(text = "", alignmentJson = text))
        assertEquals(text, dao.get(id)!!.alignmentJson)
        assertEquals("", dao.get(id)!!.text)
    }

    @Test fun cancellingAndResumingPreservesTheIndependentAlignedPrefix() {
        val alignedText = "Текст ".repeat(110_000)
        val text = alignedText + "ещё не выровненный конец"
        val alignment = metadata(alignedText)
        dao.save(Transcript(id))
        dao.start(id, hash, "test")
        dao.checkpoint(id, text, 32000, 50)
        dao.alignment(id, alignment)
        dao.cancel(id)
        val cancelled = dao.get(id)!!
        dao.update(cancelled.copy(state = Transcript.QUEUED))
        dao.start(id, hash, "test")
        val resumed = dao.pending().single()
        assertEquals(text, resumed.text)
        assertEquals(alignedText, TimedTranscript.decode(resumed.alignmentJson).text)
        assertEquals(32000L, resumed.completedSamples)
        assertEquals(50, resumed.progress)
    }

    @Test fun observingPayloadOnlyChangesDoesNotLoseRoomInvalidation() = runBlocking {
        val text = "Длинный текст ".repeat(100_000)
        dao.save(Transcript(id, state = Transcript.DONE, text = text))
        val initial = CompletableDeferred<Unit>()
        val observer = async {
            dao.observe(id).onEach { initial.complete(Unit) }.take(2).toList()
        }
        try {
            withTimeout(10_000) { initial.await() }
            // A text change alone must emit even though the small header remains identical.
            dao.update(dao.get(id)!!.copy(text = text + "конец"))
            val values = withTimeout(10_000) { observer.await() }
            assertEquals(text, values.first()!!.text)
            assertEquals(text + "конец", values.last()!!.text)
        } finally { observer.cancel() }
    }
}
