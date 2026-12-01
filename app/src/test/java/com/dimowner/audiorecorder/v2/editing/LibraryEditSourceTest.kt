package com.dimowner.audiorecorder.v2.editing

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.RecordFailure
import com.dimowner.audiorecorder.v2.data.RecordOperationRejected
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import com.dimowner.audiorecorder.v2.library.SafStorage
import com.dimowner.audiorecorder.v2.transcription.AudioBookmark
import com.dimowner.audiorecorder.v2.transcription.Transcript
import com.dimowner.audiorecorder.v2.transcription.TranscriptFiles
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LibraryEditSourceTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private lateinit var library: LibraryRepository
    private lateinit var audio: File
    private var id = 0L

    @Before fun setup() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("recording_library", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        val prefs = mockk<PrefsV2>(relaxed = true) { every { recordedRecordId } returns -1L }
        library = LibraryRepository(app, db, prefs)
        audio = temporary.newFile("meeting.wav")
        RandomAccessFile(audio, "rw").use { output ->
            WaveFile.header(output, WaveFile.pcmFormat(8000, 1), 48000)
            output.write(ByteArray(48000) { (it % 251).toByte() })
        }
        id = db.recordDao().insertRecord(RecordEntity(name = "meeting", path = audio.path, duration = 3000,
            created = 1, added = 1, removed = Long.MAX_VALUE, format = "wav", size = audio.length(), sampleRate = 8000,
            channelCount = 1, bitrate = 128000, isBookmarked = false, isWaveformProcessed = true,
            isMovedToRecycle = false, amps = intArrayOf(1, 2, 3)))
    }
    @After fun close() { db.close() }

    private suspend fun source(): AudioEditSource {
        val (record, hash) = library.prepareEditorSource(id)!!
        return AudioEditSource(record.id, hash, record.added, record.duration)
    }
    private suspend fun reject(expected: AudioEditSource, action: AudioEditAction = AudioEditAction.KEEP_RANGE) {
        try {
            library.editRecord(id, 0, action, end = 1000, expectedSource = expected)
            fail("A draft for different audio must not be committed")
        } catch (failure: RecordOperationRejected) {
            assertEquals(RecordFailure.SOURCE_CHANGED, failure.reason)
        }
    }
    private fun replacePcm(): ByteArray {
        RandomAccessFile(audio, "rw").use { output ->
            output.seek(44)
            output.write(ByteArray((audio.length() - 44).toInt()) { 42 })
        }
        return audio.readBytes()
    }

    @Test fun aLiveDraftCannotConsumeAnExternalReplacementWhenAnOlderOriginalIsArchived() = runTest {
        library.editRecord(id, 0, AudioEditAction.KEEP_RANGE, end = 2500)
        val expected = source()
        val origin = db.editDao().origin(id)!!
        val originalBytes = File(origin.audio).readBytes()
        val replacement = replacePcm()
        reject(expected)
        assertArrayEquals(replacement, audio.readBytes())
        assertArrayEquals(originalBytes, File(origin.audio).readBytes())
        assertEquals(origin, db.editDao().origin(id))
        assertEquals(2500L, db.recordDao().getRecordById(id)!!.duration)
        assertEquals(audio.path, db.recordDao().getRecordById(id)!!.path)
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun aFirstEditOfChangedAudioRollsBackOnlyItsOwnNewArchive() = runTest {
        val expected = source()
        val replacement = replacePcm()
        reject(expected)
        assertArrayEquals(replacement, audio.readBytes())
        assertNull(db.editDao().origin(id))
        assertTrue(db.editDao().jobs().isEmpty())
        assertEquals(3000L, db.recordDao().getRecordById(id)!!.duration)
    }

    @Test fun identicalBytesWithANewPublicationVersionInvalidateTheOldDraft() = runTest {
        val expected = source()
        val bytes = audio.readBytes()
        val row = db.recordDao().getRecordById(id)!!
        db.recordDao().updateRecord(row.copy(added = row.added + 1))
        reject(expected)
        assertArrayEquals(bytes, audio.readBytes())
        assertNull(db.editDao().origin(id))
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun changedDurationRejectsTheDraftBeforeArchiving() = runTest {
        val expected = source()
        val row = db.recordDao().getRecordById(id)!!
        db.recordDao().updateRecord(row.copy(duration = 2500))
        reject(expected)
        assertNull(db.editDao().origin(id))
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun renameAndFlagChangesPreserveTheSourceForSavingById() = runTest {
        val expected = source()
        assertTrue(library.renameRecord(id, "renamed"))
        assertTrue(library.setFlag(id, true))
        library.editRecord(id, 500, AudioEditAction.KEEP_RANGE, end = 2500, expectedSource = expected)
        val saved = db.recordDao().getRecordById(id)!!
        assertEquals(2000L, saved.duration)
        assertEquals("renamed.wav", File(saved.path).name)
        assertTrue(saved.isBookmarked)
    }

    @Test fun restoringUsesTheCurrentDraftIdentityRatherThanTheArchivedHash() = runTest {
        val bytes = audio.readBytes()
        library.editRecord(id, 0, AudioEditAction.KEEP_RANGE, end = 2500, expectedSource = source())
        library.editRecord(id, 0, AudioEditAction.RESTORE, expectedSource = source())
        val restored = db.recordDao().getRecordById(id)!!
        assertEquals(3000L, restored.duration)
        assertArrayEquals(bytes, File(restored.path).readBytes())
    }

    @Test fun restoringCannotOverwriteAudioReplacedSinceTheEditorOpened() = runTest {
        library.editRecord(id, 0, AudioEditAction.KEEP_RANGE, end = 2500)
        val expected = source()
        val replacement = replacePcm()
        reject(expected, AudioEditAction.RESTORE)
        assertArrayEquals(replacement, audio.readBytes())
        assertEquals(2500L, db.recordDao().getRecordById(id)!!.duration)
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun maximumUnicodeTitleSavesItsTranscriptAndBookmarksThenRestoresOriginal() = runTest {
        val title = "界".repeat(80)
        assertTrue(SafStorage.validName(title))
        assertTrue(library.renameRecord(id, title))
        audio = File(db.recordDao().getRecordById(id)!!.path)
        val bytes = audio.readBytes()
        db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = "Original text", progress = 100))
        library.saveBookmark(id, AudioBookmark("mark", 1000, "Keep"))
        library.editRecord(id, 500, AudioEditAction.KEEP_RANGE, end = 2500, expectedSource = source())
        val saved = db.recordDao().getRecordById(id)!!
        assertEquals(title, saved.name)
        assertEquals("$title.wav", File(saved.path).name)
        assertTrue(File(saved.path + ".golos").isFile)
        assertEquals("Original text", TranscriptFiles(app, db).read(id))
        assertEquals(500L, db.bookmarkDao().get(id).single().timeMs)
        assertTrue(db.editDao().jobs().isEmpty())
        library.editRecord(id, 0, AudioEditAction.RESTORE, expectedSource = source())
        assertArrayEquals(bytes, audio.readBytes())
        assertEquals(1000L, db.bookmarkDao().get(id).single().timeMs)
        assertTrue(db.editDao().jobs().isEmpty())
    }
}
