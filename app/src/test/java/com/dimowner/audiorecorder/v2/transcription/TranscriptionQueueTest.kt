package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import com.dimowner.audiorecorder.v2.library.SafStorage
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class TranscriptionQueueTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var repository: TranscriptionRepository
    private lateinit var library: LibraryRepository
    private val pcm = FloatArray(16000) { it / 16000f }
    private lateinit var engine: FakeEngine

    private class FakeEngine : SpeechEngine {
        var timing = false
        val requests = mutableListOf<SpeechLanguage>()
        override var recognitionLanguage: SpeechLanguage? = null
        var snapshot = emptyList<SpeechToken>()
        override val supportsTimings get() = timing
        override fun timedTokens() = snapshot
        var loads = 0
        var releases = 0
        var loaded = false
        var run: (FloatArray, TranscriptionCancellation, (Int, String) -> Unit) -> Int = { samples, _, commit ->
            commit(samples.size, "recognized"); samples.size
        }
        override fun open(cancellation: TranscriptionCancellation, language: SpeechLanguage): SpeechRuntime {
            requests += language
            val reused = loaded
            if (!loaded) loads++
            loaded = true
            return SpeechRuntime("test-cpu", 4, reused)
        }
        override fun transcribe(samples: FloatArray, cancellation: TranscriptionCancellation, final: Boolean, segment: (Int, String) -> Unit) = run(samples, cancellation, segment)
        override fun cancel() = Unit
        override fun close() { if (loaded) releases++; loaded = false }
    }

    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("speech-runtime", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val prefs = mockk<PrefsV2>(relaxed = true)
        every { prefs.recordedRecordId } returns -1


        val decoder = mockk<PcmAudioDecoder>()
        every { decoder.decode(any(), any(), any()) } answers {
            secondArg<() -> Unit>().invoke()
            thirdArg<(FloatArray, Long) -> Unit>().invoke(pcm, 0)
        }
        engine = FakeEngine()
        library = LibraryRepository(context, db, prefs)
        repository = TranscriptionRepository(context, db, library, engine,
            prefs, ProcessingWakeLock(context), SpeechDiagnostics(context), decoder)
    }
    @After fun cleanup() { db.close() }
    private fun recording(name: String): Long {
        val audio = File(temp.root, "$name.wav").apply { writeText("audio $name") }
        return db.recordDao().insertRecord(RecordEntity(name = name, duration = 1000, created = 1, added = 1,
            removed = Long.MAX_VALUE, path = audio.path, format = "wav", size = audio.length(), sampleRate = 16000,
            channelCount = 1, bitrate = 0, isBookmarked = false, isWaveformProcessed = false,
            isMovedToRecycle = false, amps = intArrayOf(), description = ""))
    }

    @Test fun coldProcessResumesTheQueueAndRetainsUnfinishedAudioForRecovery() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = com.dimowner.audiorecorder.v2.data.PrefsV2Impl(context)
        prefs.fullPreferenceReset()
        val interrupted = recording("interrupted")
        db.recordDao().updateRecord(db.recordDao().getRecordById(interrupted)!!.copy(duration = 0))
        prefs.recordedRecordId = interrupted
        com.dimowner.audiorecorder.v2.audio.resetRecordingSessionAfterProcessStart(prefs)
        val library = LibraryRepository(context, db, prefs)
        val decoder = mockk<PcmAudioDecoder>()
        every { decoder.decode(any(), any(), any()) } answers {
            secondArg<() -> Unit>().invoke()
            thirdArg<(FloatArray, Long) -> Unit>().invoke(pcm, 0)
        }
        val restarted = TranscriptionRepository(context, db, library, engine, prefs,
            ProcessingWakeLock(context), SpeechDiagnostics(context), decoder)
        val next = recording("queued-after-restart")
        assertTrue(restarted.enqueue(next))
        kotlinx.coroutines.withTimeout(5000) { restarted.processQueue() }
        assertEquals(Transcript.DONE, db.transcriptDao().get(next)!!.state)
        val retained = db.recordDao().getRecordById(interrupted)!!
        assertEquals(0L, retained.duration)
        assertTrue(File(retained.path).length() > 0)
    }

    @Test fun languageChoiceIsLimitedToTheRegularBilingualBuild() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(SpeechLanguage.AUTO, SpeechLanguage.fromCode("uk"))
        assertEquals(SpeechLanguage.AUTO, SpeechOptions.read(context).language)
        SpeechOptions(language = SpeechLanguage.ENGLISH).save(context)
        val expected = if (RecognitionModel.bundled.supportsLanguageChoice) SpeechLanguage.ENGLISH else SpeechLanguage.AUTO
        assertEquals(expected, SpeechOptions.read(context).language)
    }

    @Test fun queueKeepsLanguageAtEnqueueAndSavesTheDetectedLanguage() = runBlocking {
        assumeTrue(RecognitionModel.bundled.supportsLanguageChoice)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val automatic = recording("automatic")
        val manual = recording("manual")
        engine.timing = true
        engine.snapshot = listOf(SpeechToken(1, "▁recognized", 200, 240))
        assertTrue(repository.enqueue(automatic))
        SpeechOptions(language = SpeechLanguage.ENGLISH).save(context)
        assertTrue(repository.enqueue(manual))
        SpeechOptions(language = SpeechLanguage.RUSSIAN).save(context)
        assertEquals("auto", db.transcriptDao().get(automatic)!!.language)
        assertEquals("en", db.transcriptDao().get(manual)!!.language)
        engine.recognitionLanguage = SpeechLanguage.ENGLISH
        repository.processQueue()
        assertEquals(listOf(SpeechLanguage.AUTO, SpeechLanguage.ENGLISH), engine.requests)
        assertEquals("en", db.transcriptDao().get(automatic)!!.language)
        assertEquals("en", db.transcriptDao().get(manual)!!.language)
    }

    @Test fun recognizingABookmarkOnlyFileUpgradesItsDocumentAndKeepsTheBookmarks() = runBlocking {
        val id = recording("bookmarked")
        val bookmark = AudioBookmark("before-recognition", 500, "Важно")
        library.saveBookmark(id, bookmark)
        assertTrue(repository.enqueue(id))
        engine.timing = true
        engine.snapshot = listOf(SpeechToken(1, "▁recognized", 200, 240))
        repository.processQueue()
        val document = TimedTranscript.decode(File(temp.root, "bookmarked.wav.golos").readText())
        assertEquals(engine.snapshot, document.tokens)
        assertEquals("recognized", document.text)
        assertEquals(listOf(bookmark), document.bookmarks)
        assertEquals(Transcript.DONE, db.transcriptDao().get(id)!!.state)
    }

    @Test fun explicitRecognitionAfterSavingAnEditReplacesOldTokensAndRetainsBookmarks() = runBlocking {
        val id = recording("again")
        val bookmark = AudioBookmark("saved-mark", 500)
        library.saveBookmark(id, bookmark)
        engine.timing = true
        engine.snapshot = listOf(SpeechToken(1, "▁recognized", 200, 240))
        repository.enqueue(id); repository.processQueue()
        assertFalse(repository.enqueue(id))
        assertTrue(repository.enqueue(id, force = true))
        assertEquals(0L, db.transcriptDao().get(id)!!.completedSamples)
        assertTrue(db.transcriptDao().tokenRows(id).isEmpty())
        engine.snapshot = listOf(SpeechToken(2, "▁new", 300, 360))
        engine.run = { samples, _, commit -> commit(samples.size, "new"); samples.size }
        repository.processQueue()
        val document = repository.readTimed(id)!!
        assertEquals("new", document.text); assertEquals(engine.snapshot, document.tokens)
        assertEquals(listOf(bookmark), document.bookmarks)
        assertEquals(document, TimedTranscript.decode(File(temp.root, "again.wav.golos").readText()))
    }

    @Test fun recognitionWritesTokenDocumentBesideAudioAndDoesNotCreateTxt() = runBlocking {
        val id = recording("timed")
        engine.timing = true
        engine.snapshot = listOf(SpeechToken(1, "▁recognized", 200, 240))
        repository.enqueue(id); repository.processQueue()
        val row = db.transcriptDao().get(id)!!
        assertEquals(Transcript.DONE, row.state)
        val doc = TimedTranscript.decode(File(temp.root, "timed.wav.golos").readText())
        assertEquals(engine.snapshot, doc.tokens)
        assertEquals(16000L, doc.completedSamples)
        assertEquals(row.sourceHash, doc.sourceHash)
        assertFalse(File(temp.root, "timed.txt").exists())
        assertEquals(doc, repository.readTimed(id))
        assertEquals("recognized", repository.read(id))
    }

    @Test fun interruptedWindowWithNoTokensReplaysBeforePublishingTimedText() = runBlocking {
        val id = recording("timed-resume")
        engine.timing = true
        var first = true
        val sizes = mutableListOf<Int>()
        engine.run = { input, _, commit ->
            sizes += input.size
            if (first) {
                first = false
                commit(8000, "unfinished")
                runBlocking { repository.cancel(id) }
                throw java.util.concurrent.CancellationException()
            }
            engine.snapshot = listOf(SpeechToken(1, "▁complete", 0, 40))
            commit(input.size, "complete"); input.size
        }
        repository.enqueue(id); repository.processQueue()
        assertEquals(8000L, db.transcriptDao().get(id)!!.completedSamples)
        repository.enqueue(id); repository.processQueue()
        assertEquals(listOf(16000, 16000), sizes)
        val doc = TimedTranscript.decode(File(temp.root, "timed-resume.wav.golos").readText())
        assertEquals("complete", doc.text)
        assertEquals(engine.snapshot, doc.tokens)
    }

    @Test fun anExistingTxtIsLinkedBeforeQueueingAndNeverLoadsTheRecognitionModel() = runBlocking {
        val id = recording("ready")
        val existing = File(temp.root, "ready.txt").apply { writeText("Уже готовый текст") }
        assertFalse(repository.enqueue(id))
        repository.processQueue()
        val transcript = db.transcriptDao().get(id)!!
        assertEquals(Transcript.DONE, transcript.state)
        assertEquals(existing.path, transcript.sidecarPath)
        assertEquals("Уже готовый текст", repository.read(id))
        assertTrue(db.transcriptDao().pending().isEmpty())
        assertEquals(0, engine.loads)
        assertEquals("Уже готовый текст", existing.readText())
    }

    @Test fun consecutiveFilesReuseModelAndKeepDurationSnapshots() = runBlocking {
        val first = recording("first"); val second = recording("second")
        repository.enqueue(first); repository.enqueue(second)
        assertEquals(1000L, db.transcriptDao().get(first)!!.audioDurationMs)
        assertEquals("auto", db.transcriptDao().get(second)!!.language)
        repository.processQueue()
        assertEquals(1, engine.loads)
        assertEquals(1, engine.releases)
        assertEquals(Transcript.DONE, db.transcriptDao().get(first)!!.state)
        assertEquals(Transcript.DONE, db.transcriptDao().get(second)!!.state)
        assertEquals("recognized", TimedTranscript.decode(File(temp.root, "second.wav.golos").readText()).text)
    }

    @Test fun cancelledSegmentResumesAtExactSampleWithoutRepeatingWords() = runBlocking {
        val id = recording("resume")
        val sizes = mutableListOf<Int>()
        var first = true
        engine.run = { input, cancellation, commit ->
            sizes += input.size
            if (first) {
                first = false
                commit(8000, "first part")
                runBlocking { repository.cancel(id) }
                cancellation.check()
                error("Cancelled engine must stop")
            } else {
                assertEquals(pcm[8000], input.first())
                commit(input.size, "second part"); input.size
            }
        }
        repository.enqueue(id); repository.processQueue()
        assertEquals(8000L, db.transcriptDao().get(id)!!.completedSamples)
        assertEquals(Transcript.CANCELLED, db.transcriptDao().get(id)!!.state)
        repository.enqueue(id); repository.processQueue()
        val done = db.transcriptDao().get(id)!!
        assertEquals(listOf(16000, 8000), sizes)
        assertEquals("first part\nsecond part", done.text)
        assertEquals(16000L, done.completedSamples)
        assertEquals(Transcript.DONE, done.state)
    }

    @Test fun deletingTextClearsCheckpointAndKeepsAnEmptyDocumentWhileAllowingRecognitionAgain() = runBlocking {
        val id = recording("delete-text")
        repository.enqueue(id); repository.processQueue()
        val audio = File(temp.root, "delete-text.wav")
        val text = File(temp.root, "delete-text.wav.golos")
        assertTrue(text.exists())
        repository.deleteText(id)
        assertTrue(audio.exists()); assertTrue(text.exists())
        assertFalse(TimedTranscript.decode(text.readText()).hasRecognition)
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
        assertEquals(0L, db.transcriptDao().get(id)!!.completedSamples)
        assertTrue(db.transcriptDao().tokenRows(id).isEmpty())
        repository.enqueue(id); repository.processQueue()
        assertEquals(Transcript.DONE, db.transcriptDao().get(id)!!.state)
        assertEquals("recognized", TimedTranscript.decode(text.readText()).text)
    }

    @Test fun deletingWholeRecordingRemovesAudioSidecarAndDatabaseRows() = runBlocking {
        val id = recording("delete-pair")
        repository.enqueue(id); repository.processQueue()
        assertTrue(library.deleteRecord(id))
        assertFalse(File(temp.root, "delete-pair.wav").exists())
        assertFalse(File(temp.root, "delete-pair.wav.golos").exists())
        assertNull(db.recordDao().getRecordById(id))
        assertNull(db.transcriptDao().get(id))
    }

    @Test fun deletingAnActiveCheckpointCannotBeUndoneByTheRunningEngine() = runBlocking {
        val id = recording("delete-running")
        engine.run = { input, cancellation, commit ->
            commit(8000, "partial")
            runBlocking { repository.deleteText(id) }
            cancellation.check()
            commit(input.size, "must not return"); input.size
        }
        repository.enqueue(id); repository.processQueue()
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
        assertTrue(db.transcriptDao().get(id)!!.text.isEmpty())
        assertTrue(db.transcriptDao().tokenRows(id).isEmpty())
        assertTrue(File(temp.root, "delete-running.wav").exists())
        assertFalse(TimedTranscript.decode(File(temp.root, "delete-running.wav.golos").readText()).hasRecognition)
    }

    @Test fun gpuReplayDoesNotRegressCheckpointOrDuplicateCumulativeText() = runBlocking {
        val id = recording("fallback")
        engine.run = { input, _, commit ->
            commit(8000, "GPU partial")
            commit(4000, "CPU replay")
            assertEquals(8000L, db.transcriptDao().get(id)!!.completedSamples)
            commit(input.size, "CPU complete"); input.size
        }
        repository.enqueue(id); repository.processQueue()
        assertEquals("CPU complete", db.transcriptDao().get(id)!!.text)
        assertEquals(16000L, db.transcriptDao().get(id)!!.completedSamples)
    }

    @Test fun runtimePreferencesCannotChangeTheBuildSelectedModel() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("speech-runtime", Context.MODE_PRIVATE).edit()
            .putString("model", if (RecognitionModel.bundled == RecognitionModel.GIGAAM) "PARAKEET" else "GIGAAM").commit()
        val id = recording("build-model")
        repository.enqueue(id)
        assertEquals(RecognitionModel.bundled.id, db.transcriptDao().get(id)!!.engineId)
        repository.processQueue()
        assertEquals(RecognitionModel.bundled.id, db.transcriptDao().get(id)!!.engineId)
    }

    @Test fun anUnfinishedCheckpointFromAnotherBuildModelStartsFreshWithoutMixingText() = runBlocking {
        val id = recording("model-change")
        val audio = File(temp.root, "model-change.wav")
        val hash = audio.inputStream().use { SafStorage.sha256(it) }
        val previous = if (RecognitionModel.bundled == RecognitionModel.GIGAAM) RecognitionModel.PARAKEET else RecognitionModel.GIGAAM
        db.transcriptDao().save(Transcript(id, sourceHash = hash, engineId = previous.id,
            text = "old model partial text", completedSamples = 8000))
        engine.run = { input, _, commit ->
            assertEquals(pcm.size, input.size)
            commit(input.size, "new model text"); input.size
        }
        repository.processQueue()
        val done = db.transcriptDao().get(id)!!
        assertEquals(RecognitionModel.bundled.id, done.engineId)
        assertEquals("new model text", done.text)
        assertEquals(Transcript.DONE, done.state)
    }

    @Test fun completedTextFromAnotherModelIsRetained() = runBlocking {
        val id = recording("completed-model")
        val previous = if (RecognitionModel.bundled == RecognitionModel.GIGAAM) RecognitionModel.PARAKEET else RecognitionModel.GIGAAM
        db.transcriptDao().save(Transcript(id, state = Transcript.DONE, engineId = previous.id,
            text = "existing finished transcript", completedSamples = 16000, progress = 100))
        repository.enqueue(id)
        repository.processQueue()
        assertEquals("existing finished transcript", db.transcriptDao().get(id)!!.text)
        assertEquals(previous.id, db.transcriptDao().get(id)!!.engineId)
        assertEquals(0, engine.loads)
    }
}
