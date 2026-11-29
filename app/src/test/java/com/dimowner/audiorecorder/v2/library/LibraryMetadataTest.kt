package com.dimowner.audiorecorder.v2.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.audio.readDescription
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.room.*
import com.dimowner.audiorecorder.v2.editing.*
import com.dimowner.audiorecorder.v2.transcription.*
import io.mockk.*
import kotlinx.coroutines.runBlocking
import org.jaudiotagger.audio.AudioFileIO
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class LibraryMetadataTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var library: LibraryRepository
    private lateinit var audio: File
    private var id = 0L
    private val bookmark = AudioBookmark("mark", 500, "Note")

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("recording_library", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val prefs = mockk<PrefsV2>(relaxed = true)
        every { prefs.recordedRecordId } returns -1


        library = LibraryRepository(context, db, prefs)
        audio = temp.newFile("meeting.wav")
        RandomAccessFile(audio, "rw").use { out ->
            WaveFile.header(out, WaveFile.pcmFormat(8000, 1), 48000)
            out.write(ByteArray(48000) { (it % 251).toByte() })
        }
        id = db.recordDao().insertRecord(RecordEntity(name = "meeting", duration = 3000, created = 1,
            added = 1, removed = Long.MAX_VALUE, path = audio.path, format = "wav", size = audio.length(),
            sampleRate = 8000, channelCount = 1, bitrate = 128000, isBookmarked = false,
            isWaveformProcessed = true, isMovedToRecycle = false, amps = intArrayOf(1, 2, 3)))
    }

    @After fun close() { unmockkAll(); db.close() }
    private fun document() = requireNotNull(TranscriptFiles(context, db).readDocument(id))
    private fun pcm(file: File): ByteArray {
        val wave = requireNotNull(WaveFile.inspect(file))
        return RandomAccessFile(file, "r").use { it.seek(wave.dataOffset); ByteArray(wave.dataBytes.toInt()).also(it::readFully) }
    }

    @Test fun recycleAndRestoreThroughTheCommonFacadePreserveAudioWaveformAndBookmarks() = runBlocking {
        library.saveBookmark(id, bookmark)
        val before = db.recordDao().getRecordById(id)!!
        val beforeDocument = document()
        val prefs = mockk<PrefsV2>(relaxed = true)
        every { prefs.recordedRecordId } returns -1
        val source = com.dimowner.audiorecorder.v2.data.RecordsDataSourceImpl(prefs, db.recordDao(),
            mockk(relaxed = true), mockk(relaxed = true), library)
        val operations = com.dimowner.audiorecorder.v2.data.RecordOperations(source, prefs)
        assertTrue(operations.recycle(id).isSuccess)
        assertTrue(db.recordDao().getRecordById(id)!!.isMovedToRecycle)
        assertTrue(audio.exists())
        assertEquals(beforeDocument, document())
        assertTrue(operations.restore(id).isSuccess)
        assertEquals(before, db.recordDao().getRecordById(id))
        assertEquals(listOf(bookmark), db.bookmarkDao().get(id).map { it.bookmark() })
    }

    @Test fun exportResolvesTheCurrentNameAndKeepsAudioAndTextTogether() = runBlocking {
        library.saveBookmark(id, bookmark)
        val first = document().copy(text = "Speech", engineId = "test", completedSamples = 48000)
        db.transcriptDao().update(db.transcriptDao().get(id)!!.copy(state = Transcript.DONE,
            text = first.text, sourceHash = first.sourceHash, alignmentJson = first.metadataJson()))
        TranscriptFiles(context, db).ensure(id)
        assertTrue(library.renameRecord(id, "Renamed"))
        val target = File(temp.root, "export-snapshot")
        val snapshot = library.prepareExport(id, target)
        assertEquals("Renamed.wav", snapshot.audio.name)
        assertArrayEquals(pcm(File(db.recordDao().getRecordById(id)!!.path)), pcm(snapshot.audio))
        assertEquals("Speech", snapshot.text!!.readText())
    }

    @Test fun exportRejectsAnExternalChangeDuringPreparation() = runBlocking {
        val target = File(temp.root, "changed-snapshot")
        var changed = false
        try {
            library.prepareExport(id, target) {
                if (!changed && File(target, audio.name).length() > 0) {
                    changed = true
                    audio.appendText("Changed externally")
                }
            }
            fail("Expected source change rejection")
        } catch (rejected: com.dimowner.audiorecorder.v2.data.RecordOperationRejected) {
            assertEquals(com.dimowner.audiorecorder.v2.data.RecordFailure.SOURCE_CHANGED, rejected.reason)
        }
        assertTrue(changed)
        assertTrue(audio.exists())
        assertNotNull(db.recordDao().getRecordById(id))
    }

    @Test fun embeddingAndRemovingACommentRetainsTokensBookmarksAndPcm() = runBlocking {
        library.saveBookmark(id, bookmark)
        val first = document().copy(text = "Speech", engineId = "test", completedSamples = 48000,
            tokens = listOf(SpeechToken(1, "▁Speech", 100, 300)))
        db.transcriptDao().update(db.transcriptDao().get(id)!!.copy(state = Transcript.DONE,
            text = first.text, sourceHash = first.sourceHash, alignmentJson = first.metadataJson(), phase = "saving"))
        db.transcriptDao().insertTokens(first.tokens.rows(id))
        TranscriptFiles(context, db).ensure(id)
        val samples = pcm(audio)
        assertTrue(library.saveDescription(id, "Embedded note", true))
        assertEquals("Embedded note", audio.readDescription())
        assertEquals(first.copy(sourceHash = SafStorage(context).digest(audio.path)), document())
        assertEquals(audio.path, db.recordDao().getRecordById(id)!!.path)
        assertEquals(audio.length(), db.recordDao().getRecordById(id)!!.size)
        assertArrayEquals(samples, pcm(audio))
        assertTrue(library.saveDescription(id, "Database only", false))
        assertEquals("", audio.readDescription())
        assertEquals("Database only", db.recordDao().getRecordById(id)!!.description)
        assertEquals(first.tokens, document().tokens)
        assertEquals(listOf(bookmark), document().bookmarks)
        assertArrayEquals(samples, pcm(audio))
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun databaseOnlyNoteDoesNotRewriteTheAudioOrDocument() = runBlocking {
        library.saveBookmark(id, bookmark)
        val bytes = audio.readBytes()
        val before = document()
        assertTrue(library.saveDescription(id, "Room note", false))
        assertArrayEquals(bytes, audio.readBytes())
        assertEquals(before, document())
    }

    @Test fun failedTagWriteRetainsOriginalAudioAndItsDocument() = runBlocking {
        library.saveBookmark(id, bookmark)
        val bytes = audio.readBytes()
        val before = document()
        mockkStatic(AudioFileIO::class)
        every { AudioFileIO.read(any<File>()) } throws IOException("Tag writer failed")
        assertThrows(IllegalStateException::class.java) {
            runBlocking { library.saveDescription(id, "Cannot commit", true) }
        }
        assertArrayEquals(bytes, audio.readBytes())
        assertEquals(before, document())
        assertEquals("", db.recordDao().getRecordById(id)!!.description)
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun aChangedAudioCannotAcquireTheOldDocumentThroughTagEditing() = runBlocking {
        library.saveBookmark(id, bookmark)
        audio.appendText("External modification")
        val bytes = audio.readBytes()
        assertThrows(com.dimowner.audiorecorder.v2.data.RecordOperationRejected::class.java) {
            runBlocking { library.saveDescription(id, "Rejected", true) }
        }
        assertArrayEquals(bytes, audio.readBytes())
    }

    @Test fun aFailedDatabaseCommitRollsBackThePreparedAudioAndDocument() = runBlocking {
        library.saveBookmark(id, bookmark)
        val bytes = audio.readBytes()
        val before = document()
        db.openHelper.writableDatabase.execSQL("""CREATE TEMP TRIGGER fail_note BEFORE UPDATE ON records
            WHEN NEW.description = 'Reject commit' BEGIN SELECT RAISE(ABORT, 'Audit failure'); END""")
        assertThrows(android.database.sqlite.SQLiteException::class.java) {
            runBlocking { library.saveDescription(id, "Reject commit", true) }
        }
        assertArrayEquals(bytes, audio.readBytes())
        assertEquals(before, document())
        assertEquals(setOf("meeting.wav", "meeting.wav.golos"), temp.root.listFiles()!!.map { it.name }.toSet())
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun deletingTheLastEditedRecordingRemovesItsOriginalAndDocument() = runBlocking {
        library.saveBookmark(id, bookmark)
        library.editRecord(id, 500, AudioEditAction.KEEP_RANGE, end = 2500)
        val origin = requireNotNull(db.editDao().origin(id))
        val folder = requireNotNull(File(origin.audio).parentFile)
        assertTrue(library.deleteRecord(id))
        assertFalse(File(origin.audio).exists())
        assertFalse(File(origin.text).exists())
        assertFalse(folder.exists())
        assertNull(db.editDao().origin(id))
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun splitBranchesKeepTheirSharedOriginalUntilTheLastDeletion() = runBlocking {
        library.saveBookmark(id, bookmark)
        val ids = library.editRecord(id, 1500, AudioEditAction.SPLIT)
        val original = File(db.editDao().origin(id)!!.audio)
        assertTrue(library.deleteRecord(ids[0]))
        assertTrue(original.exists())
        library.editRecord(ids[1], 0, AudioEditAction.RESTORE)
        assertEquals(3000L, db.recordDao().getRecordById(ids[1])!!.duration)
        assertTrue(library.deleteRecord(ids[1]))
        assertFalse(original.exists())
    }

    @Test fun deletionPreservesUnrelatedFilesInTheArchiveDirectory() = runBlocking {
        library.editRecord(id, 500, AudioEditAction.KEEP_RANGE, end = 2500)
        val origin = db.editDao().origin(id)!!
        val unrelated = File(File(origin.audio).parentFile, "owner.txt").apply { writeText("Keep") }
        assertTrue(library.deleteRecord(id))
        assertFalse(File(origin.audio).exists())
        assertEquals("Keep", unrelated.readText())
    }

    @Test fun interruptedArchiveCleanupRetainsAJournalAndRetriesWithoutTheRecord() = runBlocking {
        library.saveBookmark(id, bookmark)
        library.editRecord(id, 500, AudioEditAction.KEEP_RANGE, end = 2500)
        val original = File(db.editDao().origin(id)!!.audio)
        mockkConstructor(SafStorage::class)
        every { anyConstructed<SafStorage>().digest(original.path, any()) } throws IOException("Temporarily unavailable")
        val prefs = mockk<PrefsV2>(relaxed = true)

        library = LibraryRepository(context, db, prefs)
        assertTrue(library.deleteRecord(id))
        assertNull(db.recordDao().getRecordById(id))
        assertTrue(original.exists())
        assertEquals(1, db.editDao().jobs().size)
        unmockkConstructor(SafStorage::class)
        // Recreate the repository too: recovery must depend on the persisted journal alone.
        LibraryRepository(context, db, prefs).recoverEdits()
        assertFalse(original.exists())
        assertTrue(db.editDao().jobs().isEmpty())
    }
}
