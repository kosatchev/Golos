package com.dimowner.audiorecorder.v2.transcription

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.editing.AudioSegment
import com.dimowner.audiorecorder.v2.editing.WaveFile
import com.dimowner.audiorecorder.v2.library.SafStorage
import java.io.RandomAccessFile
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TranscriptPatchPublicationTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var before: TimedTranscript
    private lateinit var files: TranscriptFiles
    private var id = 0L
    @Before fun setup() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        val audio = temp.newFile("owned-audit.wav")
        RandomAccessFile(audio, "rw").use { out ->
            WaveFile.header(out, WaveFile.pcmFormat(8000, 1), 32000); out.write(ByteArray(32000))
        }
        id = db.recordDao().insertRecord(RecordEntity(name = "Synthetic", path = audio.path, duration = 2000,
            created = 1, added = 1, removed = Long.MAX_VALUE, format = "wav", size = audio.length(),
            sampleRate = 8000, channelCount = 1, bitrate = 0, isBookmarked = false,
            isWaveformProcessed = false, isMovedToRecycle = false, amps = intArrayOf()))
        before = TimedTranscript(text = "«А»,«Б»", sourceHash = SafStorage(app).digest(audio.path), durationMs = 2000,
            engineId = "test", completedSamples = 32000,
            tokens = listOf(SpeechToken(1, "▁А", 100, 500), SpeechToken(2, "▁Б", 1000, 1500))).validated()
        write(before)
        files = TranscriptFiles(app, db)
        files.ensure(id)
        assertNotNull(files.readTimed(id))
    }
    private fun write(document: TimedTranscript) = db.runInTransaction {
        db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = document.text, progress = 100,
            sourceHash = document.sourceHash, engineId = document.engineId, completedSamples = document.completedSamples,
            audioDurationMs = document.durationMs, alignmentJson = document.metadataJson()))
        db.transcriptDao().deleteTokens(id)
        db.transcriptDao().insertTokens(document.tokens.rows(id))
    }
    @After fun close() { db.close() }
    @Test fun canonicalSingleReplacementProvidesAPersistenceControl() {
        files.updateBookmarks(id, emptyList(), transform = { doc -> TranscriptFragmentPatch.apply(doc, listOf(
            TranscriptFragmentPatch.Replacement(AudioSegment(1000, 1500), listOf(SpeechToken(3, "▁«Второй»", 1000, 1500))))) })
        val stored = requireNotNull(files.readTimed(id))
        assertEquals("«А»,«Второй»", stored.text)
        assertTrue(TranscriptFragmentPatch.ranges(stored, listOf(AudioSegment(1100, 1200))).isNotEmpty())
    }
    @Test fun canonicalPublicationMustRejectOrPreserveUsabilityAfterOverlappingTextEdits() {
        val replacements = listOf(
            TranscriptFragmentPatch.Replacement(AudioSegment(100, 500), listOf(SpeechToken(3, "▁«Первый»,«", 100, 500))),
            TranscriptFragmentPatch.Replacement(AudioSegment(1000, 1500), listOf(SpeechToken(4, "▁«Второй»", 1000, 1500))))
        try { files.updateBookmarks(id, emptyList(), transform = { TranscriptFragmentPatch.apply(it, replacements) }) }
        catch (_: IllegalArgumentException) { assertEquals(before.text, db.transcriptDao().get(id)?.text); return }
        val stored = requireNotNull(files.readTimed(id))
        assertEquals(stored.text, db.transcriptDao().get(id)?.text)
        // If publication succeeded, the persisted document must support another fragment recognition.
        assertTrue(TranscriptFragmentPatch.ranges(stored, listOf(AudioSegment(1100, 1200))).isNotEmpty())
    }
    @Test fun rejectedOverlappingTextEditsLeaveRoomAndTheCanonicalDocumentExact() {
        val original = requireNotNull(files.readTimed(id))
        val row = db.transcriptDao().get(id)
        val sidecar = java.io.File(requireNotNull(row).sidecarPath)
        val bytes = sidecar.readBytes()
        val replacements = listOf(
            TranscriptFragmentPatch.Replacement(AudioSegment(100, 500), listOf(SpeechToken(3, "▁«Первый»,«", 100, 500))),
            TranscriptFragmentPatch.Replacement(AudioSegment(1000, 1500), listOf(SpeechToken(4, "▁«Второй»", 1000, 1500))))
        assertThrows(IllegalArgumentException::class.java) {
            files.updateBookmarks(id, emptyList(), transform = { TranscriptFragmentPatch.apply(it, replacements) })
        }
        assertEquals(row, db.transcriptDao().get(id))
        assertEquals(original, files.readTimed(id))
        assertArrayEquals(bytes, sidecar.readBytes())
        assertTrue(TranscriptFragmentPatch.ranges(original, listOf(AudioSegment(1100, 1200))).isNotEmpty())
    }
    @Test fun anUnalignedReplacementCannotPublishEvenWhenTextSpansDoNotOverlap() {
        val original = requireNotNull(files.readTimed(id))
        val row = requireNotNull(db.transcriptDao().get(id))
        val sidecar = java.io.File(row.sidecarPath)
        val bytes = sidecar.readBytes()
        assertThrows(IllegalArgumentException::class.java) {
            files.updateBookmarks(id, emptyList(), transform = { document ->
                TranscriptFragmentPatch.apply(document, listOf(TranscriptFragmentPatch.Replacement(
                    AudioSegment(1000, 1500), listOf(SpeechToken(3, "В", 1000, 1500)))))
            })
        }
        assertEquals(row, db.transcriptDao().get(id))
        assertEquals(original, files.readTimed(id))
        assertArrayEquals(bytes, sidecar.readBytes())
    }

}
