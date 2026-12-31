package com.dimowner.audiorecorder.v2.transcription

import androidx.test.platform.app.InstrumentationRegistry
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.editing.AudioEditSource
import com.dimowner.audiorecorder.v2.editing.AudioSegment
import com.dimowner.audiorecorder.v2.library.LibraryEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CancellationException

/** Public FLEURS clips ru_ru 1917 and en_us 1904. Only prototypes exercise the live queue. */
class TinyAsrSmokeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun assertIsolatedPrototype(packageName: String) {
        val suffix = when (RecognitionModel.bundled) {
            RecognitionModel.TINYASR_SMALL -> ".tinyasr.debug"
            RecognitionModel.TINYASR_MEDIUM -> ".tinyasr.medium.debug"
            RecognitionModel.TINYASR_LARGE -> ".tinyasr.large.debug"
            else -> error("Expected a TinyASR prototype")
        }
        assertTrue(packageName.endsWith(suffix))
    }

    @Test fun queuedAudioSavesTimedDocumentAndRetimesOnlySelectedWords() = runBlocking(Dispatchers.IO) {
        val context = instrumentation.targetContext
        assumeTrue("Queue checks require an isolated prototype", context.packageName != "com.dimowner.audiorecorder.debug")
        assertIsolatedPrototype(context.packageName)
        val db = AppDatabase.getDatabase(context)
        val dao = db.transcriptDao()
        val fragments = db.transcriptFragmentDao()
        assumeTrue(dao.pendingHeaders().isEmpty() && fragments.pending().isEmpty())
        val library = EntryPointAccessors.fromApplication(context, LibraryEntryPoint::class.java).library()
        val directory = File(context.cacheDir, "tinyasr-${UUID.randomUUID()}")
        check(directory.mkdir())
        var ownedId: Long? = null
        try {
            val audio = File(directory, "fleurs-ru.wav")
            instrumentation.context.assets.open(audio.name).use { input ->
                audio.outputStream().use { input.copyTo(it) }
            }
            val duration = (audio.length() - 44) / 32
            val record = RecordEntity(name = audio.name, duration = duration, created = 1, added = 1,
                removed = Long.MAX_VALUE, path = audio.path, format = "wav", size = audio.length(),
                sampleRate = 16000, channelCount = 1, bitrate = 256000, isBookmarked = false,
                isWaveformProcessed = false, isMovedToRecycle = false, amps = intArrayOf())
            val id = db.recordDao().insertRecord(record)
            ownedId = id
            assertTrue(library.queueTranscript(id, RecognitionModel.bundled.id, System.currentTimeMillis()))
            assertTrue(TranscriptionService.request(context))
            // Room commits the document first. Its pending marker is cleared after the file write.
            val pending = context.getString(R.string.transcription_file_pending)
            suspend fun awaitPublication() = withTimeout(60_000) {
                while (true) {
                    val row = requireNotNull(dao.header(id))
                    check(row.state != Transcript.FAILED) { row.error }
                    check(row.fileError.isEmpty() || row.fileError == pending) { row.fileError }
                    if (row.state == Transcript.DONE && row.sidecarPath.isNotEmpty() && row.fileError.isEmpty()) break
                    delay(100)
                }
            }
            awaitPublication()
            val sidecar = File(directory, TimedTranscript.fileName(audio.name))
            assertTrue(sidecar.isFile)
            val original = TimedTranscript.decode(sidecar.readText()).validated()
            assertEquals(RecognitionModel.bundled.id, original.engineId)
            assertTrue(original.text.contains("местах Рима", ignoreCase = true))
            assertEquals(original.words(), library.readTimedTranscript(id)?.words())

            val source = AudioEditSource(id, original.sourceHash, record.added, duration)
            val range = AudioSegment(1520L, 2380L)
            assertTrue(library.queueTranscriptFragment(source, listOf(range), System.currentTimeMillis()))
            assertTrue(TranscriptionService.request(context))
            withTimeout(60_000) {
                while (fragments.get(id)?.state in listOf(Transcript.QUEUED, Transcript.RUNNING)) delay(100)
            }
            assertEquals(Transcript.DONE, fragments.get(id)?.state)
            awaitPublication()
            val updated = TimedTranscript.decode(sidecar.readText()).validated()
            assertEquals(original.sourceHash, updated.sourceHash)
            assertEquals(original.words().first(), updated.words().first())
            assertEquals(original.words().last(), updated.words().last())
            assertEquals(updated.words(), library.readTimedTranscript(id)?.words())
        } finally {
            ownedId?.let { db.recordDao().deleteRecordById(it) }
            directory.deleteRecursively()
        }
    }

    private fun fixture(name: String = "fleurs-ru.wav"): FloatArray {
        val wav = instrumentation.context.assets.open(name).use { it.readBytes() }
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        check(header.getInt(24) == 16000 && header.getShort(22).toInt() == 1 &&
            header.getShort(34).toInt() == 16 && header.getInt(40) == wav.size - 44)
        header.position(44)
        return FloatArray(header.remaining() / 2) { header.short / 32768f }
    }

    @Test fun selectsEnglishAfterSilenceAndResetsBetweenRecordings() {
        assumeTrue(RecognitionModel.bundled.supportsLanguageChoice)
        val engine = TinyAsrEngine(instrumentation.targetContext)
        val job = TranscriptionCancellation()
        try {
            engine.open(job)
            engine.transcribe(FloatArray(32000), job, true) { _, s -> assertEquals("", s) }
            assertEquals(SpeechLanguage.AUTO, engine.recognitionLanguage)
            engine.transcribe(fixture("fleurs-en.wav"), job, true) { _, s ->
                assertTrue(s.contains("communication channels", ignoreCase = true))
            }
            assertEquals(SpeechLanguage.ENGLISH, engine.recognitionLanguage)
            assertTrue(engine.timedTokens().first().startMs in 800L..1350L)
            assertTrue(engine.open(job).reused)
            assertEquals(SpeechLanguage.AUTO, engine.recognitionLanguage)
            engine.transcribe(fixture(), job, true) { _, s -> assertTrue(s.contains("Рима")) }
            assertEquals(SpeechLanguage.RUSSIAN, engine.recognitionLanguage)
            for (manual in listOf(SpeechLanguage.ENGLISH, SpeechLanguage.RUSSIAN)) {
                assertTrue(engine.open(job, manual).reused)
                assertEquals(manual, engine.recognitionLanguage)
            }
        } finally {
            engine.close()
        }
    }

    @Test fun recognizesRussianWithOriginalTimelineAndReusesModelAfterCancellation() {
        val context = instrumentation.targetContext
        if (context.packageName == "com.dimowner.audiorecorder.debug") {
            assertEquals(RecognitionModel.TINYASR_MEDIUM, RecognitionModel.bundled)
        } else {
            assertIsolatedPrototype(context.packageName)
        }
        val engine = TinyAsrEngine(context)
        val pcm = fixture()
        val job = TranscriptionCancellation()
        try {
            val runtime = engine.open(job)
            assertEquals("cpu", runtime.backend)
            assertFalse(runtime.reused)
            var commits = 0
            val consumed = engine.transcribe(pcm, job, true) { count, text ->
                commits++
                assertEquals(pcm.size, count)
                assertTrue(text.contains("местах Рима", ignoreCase = true))
            }
            assertEquals(1, commits)
            assertEquals(pcm.size, consumed)
            assertEquals(SpeechLanguage.RUSSIAN, engine.recognitionLanguage)
            val text = requireNotNull(engine.timedText())
            val tokens = engine.timedTokens()
            val document = TimedTranscript(text = text, sourceHash = "", durationMs = pcm.size / 16L,
                engineId = RecognitionModel.bundled.id, completedSamples = consumed.toLong(), tokens = tokens)
                .validated()
            val words = document.words()
            assertEquals(text, words.joinToString(" ") { it.text })
            // This clip's first word starts at about 820 ms before adding the 500 ms lead-in.
            assertTrue(words.first().startMs in 600L..1050L)

            job.cancelled.set(true)
            assertThrows(CancellationException::class.java) {
                engine.transcribe(pcm, job, true) { _, _ -> fail("Cancelled checkpoint") }
            }
            val next = TranscriptionCancellation()
            assertTrue(engine.open(next).reused)
            assertEquals(32000, engine.transcribe(FloatArray(32000), next, true) { _, s -> assertEquals("", s) })
            assertTrue(engine.timedTokens().isEmpty())

            val window = RecognitionModel.bundled.windowSamples
            val longPcm = FloatArray(window + pcm.size)
            pcm.copyInto(longPcm)
            pcm.copyInto(longPcm, window)
            val combined = mutableListOf<SpeechToken>()
            var completed = 0L
            val buffer = SpeechWindowBuffer(0L, window) { data, base, final ->
                assertEquals(completed, base)
                val count = engine.transcribe(data, next, final) { at, _ -> completed = base + at }
                combined += engine.timedTokens().map { word ->
                    word.copy(startMs = word.startMs + base / 16, endMs = word.endMs + base / 16)
                }
                count
            }
            buffer.accept(longPcm, 0)
            assertTrue(completed in 1L until window.toLong())
            buffer.finish()
            assertEquals(longPcm.size.toLong(), completed)
            val repeated = document.copy(durationMs = longPcm.size / 16L, text = "$text\n$text",
                completedSamples = completed, tokens = combined).validated().words()
            assertEquals(words.size * 2, repeated.size)
            assertTrue(repeated[words.size].startMs in 40600L..41050L)
        } finally {
            engine.close()
        }
    }
}
