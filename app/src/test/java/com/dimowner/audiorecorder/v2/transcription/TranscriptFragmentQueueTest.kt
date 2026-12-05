package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.editing.AudioEditSource
import com.dimowner.audiorecorder.v2.editing.AudioSegment
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import io.mockk.*
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class TranscriptFragmentQueueTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var repository: TranscriptionRepository
    private lateinit var library: LibraryRepository
    private lateinit var source: AudioEditSource
    private lateinit var original: TimedTranscript
    private lateinit var audio: File
    private lateinit var engine: SpeechEngine
    private var duringDecode: () -> Unit = {}
    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val prefs = mockk<PrefsV2>(relaxed = true)
        every { prefs.recordedRecordId } returns -1
        audio = temp.newFile("record.wav").apply { writeText("owned test fixture") }
        val id = db.recordDao().insertRecord(RecordEntity(name = "Record", duration = 3000, created = 1, added = 1,
            removed = Long.MAX_VALUE, path = audio.path, format = "wav", size = audio.length(), sampleRate = 16000,
            channelCount = 1, bitrate = 0, isBookmarked = false, isWaveformProcessed = false,
            isMovedToRecycle = false, amps = intArrayOf(), description = ""))
        val hash = MessageDigest.getInstance("SHA-256").digest(audio.readBytes()).joinToString("") { "%02x".format(it) }
        source = AudioEditSource(id, hash, 1, 3000)
        original = TimedTranscript(text = "Один  два\nТри.", sourceHash = hash, durationMs = 3000,
            engineId = "test", completedSamples = 48000,
            tokens = listOf(SpeechToken(1, "▁Один", 100, 500), SpeechToken(2, "▁два", 1000, 1600), SpeechToken(3, "▁Три.", 2400, 2800)))
        db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = original.text,
            sourceHash = hash, alignmentJson = original.metadataJson(), audioDurationMs = 3000))
        db.transcriptDao().insertTokens(original.tokens.rows(id))
        library = LibraryRepository(context, db, prefs)
        engine = mockk<SpeechEngine>(relaxed = true)
        every { engine.supportsTimings } returns true
        every { engine.transcribe(any(), any(), any(), any()) } answers {
            fourthArg<(Int, String) -> Unit>().invoke(firstArg<FloatArray>().size, "новое")
            firstArg<FloatArray>().size
        }
        every { engine.timedTokens() } returns listOf(SpeechToken(4, "▁новое", 500, 1100))
        val decoder = mockk<PcmAudioDecoder>()
        every { decoder.decodeRange(any(), 500L, 2100L, any(), any()) } answers {
            duringDecode()
            arg<() -> Unit>(3).invoke()
            arg<(FloatArray, Long) -> Unit>(4).invoke(FloatArray(1600 * 16) { .1f }, 0)
        }
        repository = TranscriptionRepository(context, db, library, engine, prefs,
            ProcessingWakeLock(context), SpeechDiagnostics(context), decoder)
    }
    @After fun close() { db.close() }
    private suspend fun enqueue() = repository.enqueueFragment(source, listOf(AudioSegment(1200, 1400)))

    @Test fun queuedAndRunningWorkRetainsTheOldDocumentUntilOneFinalPublication() = runBlocking {
        assertTrue(enqueue())
        assertEquals(original.text, library.readTimedTranscript(source.recordId)!!.text)
        duringDecode = { assertEquals(original.text, library.readTimedTranscript(source.recordId)!!.text) }
        repository.processQueue()
        val document = library.readTimedTranscript(source.recordId)!!
        assertEquals("Один  новое\nТри.", document.text)
        assertEquals(original.tokens.first(), document.tokens.first())
        assertEquals(original.tokens.last(), document.tokens.last())
        assertEquals(Transcript.DONE, db.transcriptFragmentDao().get(source.recordId)!!.state)
        assertEquals("owned test fixture", audio.readText())
        assertTrue(File(audio.parentFile, TimedTranscript.fileName(audio.name)).exists())
    }
    @Test fun timingOnlyCorrectionPublishesANewAlignmentRevision() = runBlocking {
        every { engine.timedTokens() } returns listOf(SpeechToken(4, "▁два", 540, 1000))
        assertTrue(enqueue())
        repository.processQueue()
        val row = db.transcriptDao().get(source.recordId)!!
        assertEquals(original.text, row.text)
        assertEquals(1L, row.alignmentRevision)
        assertEquals(1040L, library.readTimedTranscript(source.recordId)!!.tokens[1].startMs)
    }
    @Test fun cancellationLeavesTheReadyTranscriptAndItsTokensUntouched() = runBlocking {
        assertTrue(enqueue())
        duringDecode = { db.transcriptFragmentDao().cancel(source.recordId) }
        repository.processQueue()
        assertEquals(original, library.readTimedTranscript(source.recordId))
        assertEquals(Transcript.CANCELLED, db.transcriptFragmentDao().get(source.recordId)!!.state)
        assertEquals(Transcript.DONE, db.transcriptDao().header(source.recordId)!!.state)
    }
    @Test fun concurrentTextChangeRejectsStaleRecognitionWithoutOverwritingTheNewerText() = runBlocking {
        assertTrue(enqueue())
        duringDecode = {
            val current = db.transcriptDao().get(source.recordId)!!
            db.transcriptDao().update(current.copy(text = original.text + "!", alignmentJson = original.copy(text = original.text + "!").metadataJson()))
        }
        repository.processQueue()
        assertEquals(original.text + "!", db.transcriptDao().get(source.recordId)!!.text)
        assertEquals(original.tokens, db.transcriptDao().tokenRows(source.recordId).map { it.token() })
        assertEquals(Transcript.FAILED, db.transcriptFragmentDao().get(source.recordId)!!.state)
    }
    @Test fun interruptedRequestRestartsWithoutDiscardingThePreviousTranscript() = runBlocking {
        assertTrue(enqueue())
        val job = db.transcriptFragmentDao().get(source.recordId)!!
        db.transcriptFragmentDao().start(job.recordId, job.requestId)
        assertFalse(enqueue())
        repository.processQueue()
        assertEquals("Один  новое\nТри.", library.readTimedTranscript(source.recordId)!!.text)
        assertEquals(Transcript.DONE, db.transcriptFragmentDao().get(source.recordId)!!.state)
    }
}
