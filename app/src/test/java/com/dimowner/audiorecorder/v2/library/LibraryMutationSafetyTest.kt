package com.dimowner.audiorecorder.v2.library

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.model.RecordedAudioMetadata
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.editing.AudioEditAction
import com.dimowner.audiorecorder.v2.editing.WaveFile
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LibraryMutationSafetyTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var library: LibraryRepository
    private lateinit var prefs: PrefsV2
    private lateinit var audio: File
    private var id = 0L
    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("recording_library", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        prefs = mockk(relaxed = true) { every { recordedRecordId } returns -1L }
        library = LibraryRepository(context, db, prefs)
        audio = temporary.newFile("meeting.wav")
        RandomAccessFile(audio, "rw").use { out ->
            WaveFile.header(out, WaveFile.pcmFormat(8000, 1), 16000)
            out.write(ByteArray(16000))
        }
        id = db.recordDao().insertRecord(RecordEntity(name = "meeting", duration = 1000, created = 1,
            added = 1, removed = Long.MAX_VALUE, path = audio.path, format = "wav", size = audio.length(),
            sampleRate = 8000, channelCount = 1, bitrate = 0, isBookmarked = false,
            isWaveformProcessed = false, isMovedToRecycle = false, amps = intArrayOf()))
    }
    @After fun close() = db.close()

    @Test fun finishingWaveformCannotUndoRecycleFlagOrDescription() = runBlocking {
        val source = requireNotNull(library.prepareWaveform(id))
        assertEquals(1, library.setRecycled(listOf(id), true))
        assertTrue(library.setFlag(id, true))
        assertTrue(library.saveDescription(id, "Keep my note", false))
        assertTrue(library.saveWaveform(source, intArrayOf(1, 2, 3)))
        val saved = db.recordDao().getRecordById(id)!!
        assertTrue(saved.isMovedToRecycle)
        assertTrue(saved.isBookmarked)
        assertEquals("Keep my note", saved.description)
        assertArrayEquals(intArrayOf(1, 2, 3), saved.amps)
    }

    @Test fun oldWaveformCannotPublishAfterAnAudioEdit() = runBlocking {
        val source = requireNotNull(library.prepareWaveform(id))
        library.editRecord(id, 100, AudioEditAction.KEEP_RANGE, end = 900)
        val edited = db.recordDao().getRecordById(id)!!
        assertFalse(library.saveWaveform(source, intArrayOf(999)))
        assertEquals(edited, db.recordDao().getRecordById(id))
        assertEquals(800L, edited.duration)
    }

    @Test fun sameSizeExternalReplacementInvalidatesWaveform() = runBlocking {
        val source = requireNotNull(library.prepareWaveform(id))
        RandomAccessFile(audio, "rw").use { it.seek(60); it.writeByte(123) }
        assertFalse(library.saveWaveform(source, intArrayOf(999)))
        assertFalse(db.recordDao().getRecordById(id)!!.isWaveformProcessed)
    }

    @Test fun captureFinalizationDoesNotReplaceUserMetadataAndCannotRepeatAfterEditing() = runBlocking {
        db.recordDao().updateRecord(db.recordDao().getRecordById(id)!!.copy(duration = 0))
        library.setFlag(id, true)
        library.saveDescription(id, "Keep", false)
        library.setRecycled(listOf(id), true)
        val metadata = RecordedAudioMetadata(1000, "wav", audio.length(), 8000, 1, 0)
        assertTrue(library.finishRecording(id, audio.path, metadata, intArrayOf(10)))
        val saved = db.recordDao().getRecordById(id)!!
        assertEquals("Keep", saved.description); assertTrue(saved.isBookmarked); assertTrue(saved.isMovedToRecycle)
        assertFalse(library.finishRecording(id, audio.path, metadata.copy(duration = 2000), intArrayOf()))
        assertEquals(saved, db.recordDao().getRecordById(id))
    }

    @Test fun metadataCacheCannotOverwriteANewerNote() = runBlocking {
        library.saveDescription(id, "New note", false)
        assertFalse(library.cacheDescription(id, audio.path, "Old embedded note"))
        assertEquals("New note", db.recordDao().getRecordById(id)!!.description)
    }

    @Test fun renameRecoversBothFilePromotionsAfterDatabasePublicationWasInterrupted() = runBlocking {
        library.saveBookmark(id, com.dimowner.audiorecorder.v2.transcription.AudioBookmark("mark", 400, "Keep"))
        val renamed = File(temporary.root, "Renamed.wav")
        db.openHelper.writableDatabase.execSQL("""CREATE TEMP TRIGGER reject_promotion BEFORE UPDATE ON records
            WHEN NEW.path = '${renamed.path}' BEGIN SELECT RAISE(ABORT, 'Interrupted publication'); END""")
        assertTrue(library.renameRecord(id, "Renamed"))
        assertTrue(renamed.exists())
        assertTrue(db.editDao().jobs().isNotEmpty())
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_promotion")
        LibraryRepository(context, db, prefs).recoverEdits()
        val row = db.recordDao().getRecordById(id)!!
        assertEquals(renamed.path, row.path); assertEquals("Renamed", row.name)
        assertTrue(File(temporary.root, "Renamed.wav.golos").exists())
        assertEquals("Keep", db.bookmarkDao().get(id).single().comment)
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun overlappingProcessingLeasesRemainIndependentAndCloseOnlyOnce() {
        val processing = ProcessingRecords()
        val decode = processing.acquire(id)
        val edit = processing.acquire(id)
        decode.close(); decode.close()
        assertTrue(id in processing.ids)
        edit.close()
        assertFalse(id in processing.ids)
    }
}
