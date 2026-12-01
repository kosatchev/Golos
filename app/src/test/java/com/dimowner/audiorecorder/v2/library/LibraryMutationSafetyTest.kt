package com.dimowner.audiorecorder.v2.library

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.RecordsDataSource
import com.dimowner.audiorecorder.v2.data.RecordsDataSourceImpl
import com.dimowner.audiorecorder.v2.app.removeOutdatedTrashRecords
import com.dimowner.audiorecorder.v2.audio.BrokenRecordRestorer
import com.dimowner.audiorecorder.v2.data.model.RecordedAudioMetadata
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.editing.*
import com.dimowner.audiorecorder.v2.data.RecordFailure
import com.dimowner.audiorecorder.v2.data.RecordOperationRejected
import com.dimowner.audiorecorder.v2.transcription.*
import com.google.gson.Gson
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

    private fun recordsSource() = RecordsDataSourceImpl(prefs, db.recordDao(), mockk(relaxed = true),
        BrokenRecordRestorer(), library)

    @Test fun lostDeletionRechecksReturnedAudioAndPreservesItsMetadata() = runBlocking {
        val bytes = audio.readBytes()
        assertTrue(audio.delete())
        db.recordDao().updateRecord(db.recordDao().getRecordById(id)!!.copy(description = "Keep my note", isBookmarked = true))
        val stale = recordsSource().getRecord(id)!!
        db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = "Keep this transcript"))
        val mark = AudioBookmark("keep", 100, "Keep this bookmark")
        db.bookmarkDao().replace(id, listOf(mark))
        val origin = EditOrigin(id, temporary.newFile("original.wav").path, "", "original metadata")
        db.editDao().save(origin)
        audio.writeBytes(bytes)
        assertFalse(recordsSource().deleteLostRecord(stale.id))
        assertEquals(stale, recordsSource().getRecord(id))
        assertEquals("Keep this transcript", db.transcriptDao().get(id)!!.text)
        assertEquals(listOf(mark), db.bookmarkDao().get(id).map { it.bookmark() })
        assertEquals(origin, db.editDao().origin(id))
        assertArrayEquals(bytes, audio.readBytes())
    }

    @Test fun lostDeletionUsesTheCurrentLocationAfterARename() = runBlocking {
        val moved = File(temporary.root, "renamed.wav")
        assertTrue(audio.renameTo(moved))
        db.recordDao().updateLocation(id, moved.path)
        assertFalse(recordsSource().deleteLostRecord(id))
        assertEquals(moved.path, db.recordDao().getRecordById(id)!!.path)
        assertTrue(moved.exists())
    }

    @Test fun lostDeletionCannotForgetAnActiveOrProcessingRecording() = runBlocking {
        assertTrue(audio.delete())
        every { prefs.recordedRecordId } returns id
        assertFalse(recordsSource().deleteLostRecord(id))
        every { prefs.recordedRecordId } returns -1L
        library.processing(id).use { assertFalse(recordsSource().deleteLostRecord(id)) }
        assertNotNull(db.recordDao().getRecordById(id))
    }

    @Test fun lostDeletionCannotForgetManagedOrUnavailableDocumentAudio() = runBlocking {
        assertTrue(audio.delete())
        db.recordDao().updateLocation(id, "content://unavailable/document/opaque")
        assertFalse(recordsSource().deleteLostRecord(id))
        db.recordDao().updateLocation(id, audio.path)
        db.libraryDao().save(LibraryEntry(id, "content://unavailable/tree/root", "", "",
            sourcePath = audio.path, state = LibraryEntry.WAITING))
        assertFalse(recordsSource().deleteLostRecord(id))
        assertNotNull(db.recordDao().getRecordById(id))
    }

    @Test fun lostDeletionCannotBypassTheRecycleBin() = runBlocking {
        assertTrue(audio.delete())
        library.setRecycled(listOf(id), true)
        assertFalse(recordsSource().deleteLostRecord(id))
        assertTrue(db.recordDao().getRecordById(id)!!.isMovedToRecycle)
    }

    @Test fun lostDeletionForgetsAnAbsentLocalFileAndPreservesNeighbouringFiles() = runBlocking {
        assertTrue(audio.delete())
        val text = temporary.newFile("meeting.txt").apply { writeText("Keep the user's TXT") }
        db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = text.readText(), sidecarPath = text.path))
        every { prefs.activeRecordId } returns id
        assertTrue(recordsSource().deleteLostRecord(id))
        assertNull(db.recordDao().getRecordById(id))
        assertNull(db.transcriptDao().get(id))
        assertEquals("Keep the user's TXT", text.readText())
        io.mockk.verify { prefs.activeRecordId = -1L }
    }

    @Test fun expiryCannotDeleteARecordingRestoredAfterTheTrashSnapshotWasRead() = runBlocking {
        val data = recordsSource()
        db.recordDao().updateRecord(db.recordDao().getRecordById(id)!!.copy(isMovedToRecycle = true, removed = 1))
        val stale = data.getMovedToRecycleRecords()
        val racing = object : RecordsDataSource by data {
            override suspend fun getMovedToRecycleRecords(): List<com.dimowner.audiorecorder.v2.data.model.Record> {
                assertTrue(data.restoreRecordFromRecycle(id))
                return stale
            }
        }
        racing.removeOutdatedTrashRecords()
        assertFalse(db.recordDao().getRecordById(id)!!.isMovedToRecycle)
        assertTrue(audio.exists())
    }

    @Test fun aNewRecycleOperationInvalidatesAnOlderDeletionRequest() = runBlocking {
        db.recordDao().updateRecord(db.recordDao().getRecordById(id)!!.copy(isMovedToRecycle = true, removed = 1))
        assertEquals(1, library.setRecycled(listOf(id), false))
        assertEquals(1, library.setRecycled(listOf(id), true))
        assertFalse(library.deleteRecycledRecord(id, 1))
        assertTrue(db.recordDao().getRecordById(id)!!.isMovedToRecycle)
        assertTrue(audio.exists())
    }

    @Test fun expiryStillDeletesAnUnchangedExpiredEntryAndItsOwnedFiles() = runBlocking {
        db.recordDao().updateRecord(db.recordDao().getRecordById(id)!!.copy(isMovedToRecycle = true, removed = 1))
        recordsSource().removeOutdatedTrashRecords()
        assertNull(db.recordDao().getRecordById(id))
        assertFalse(audio.exists())
    }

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

    @Test fun oversizedUnicodeNamesAreRejectedBeforePublishingAJournal() = runBlocking {
        val before = db.recordDao().getRecordById(id)!!
        try {
            library.renameRecord(id, "я".repeat(130))
            fail("Expected invalid name")
        } catch (failure: RecordOperationRejected) { assertEquals(RecordFailure.INVALID_NAME, failure.reason) }
        assertEquals(before, db.recordDao().getRecordById(id))
        assertTrue(db.editDao().jobs().isEmpty())
        assertTrue(audio.exists())
        assertTrue(library.renameRecord(id, "valid"))
    }

    @Test fun maximumUnicodeNameStillAllowsBookmarkPublicationAndRename() = runBlocking {
        val name = "я".repeat(120)
        assertTrue(library.renameRecord(id, name))
        val mark = AudioBookmark("long-name", 400, "Keep")
        library.saveBookmark(id, mark)
        assertEquals(listOf(mark), TranscriptFiles(context, db).readDocument(id)!!.bookmarks)
        assertTrue(library.renameRecord(id, "short"))
        assertTrue(File(temporary.root, "short.wav.golos").exists())
        assertEquals(listOf(mark), TranscriptFiles(context, db).readDocument(id)!!.bookmarks)
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun aLegacyOversizedAudioRenameCanBeCorrectedWithoutLosingTheSource() = runBlocking {
        val name = "я".repeat(130)
        val hash = SafStorage(context).digest(audio.path)
        db.recordDao().updateLocationAndName(id, audio.path, name)
        val job = LibraryEdits.Journal("old-rename", committed = true, promotions = mutableListOf(
            LibraryEdits.Promotion(id, audio.parent!!, audio.path, "$name.wav", hash, false)))
        db.editDao().save(EditJob(job.id, Gson().toJson(job)))
        assertTrue(library.renameRecord(id, "corrected"))
        val row = db.recordDao().getRecordById(id)!!
        assertEquals("corrected", row.name)
        assertEquals(hash, SafStorage(context).digest(row.path))
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun aLegacyRenameCanRecoverWhenAudioMovedButItsDocumentNameWasTooLong() = runBlocking {
        val mark = AudioBookmark("retained", 400, "Keep")
        library.saveBookmark(id, mark)
        val text = db.transcriptDao().get(id)!!.sidecarPath
        val name = "я".repeat(125)
        val target = File(audio.parentFile, "$name.wav")
        assertTrue(audio.renameTo(target))
        db.recordDao().updateLocationAndName(id, target.path, name)
        val store = SafStorage(context)
        val job = LibraryEdits.Journal("old-document-rename", committed = true, promotions = mutableListOf(
            LibraryEdits.Promotion(id, audio.parent!!, audio.path, target.name, store.digest(target.path), false, done = true),
            LibraryEdits.Promotion(id, audio.parent!!, text, target.name + ".golos", store.digest(text), true)))
        db.editDao().save(EditJob(job.id, Gson().toJson(job)))
        assertTrue(library.renameRecord(id, "corrected"))
        assertEquals(listOf(mark), TranscriptFiles(context, db).readDocument(id)!!.bookmarks)
        assertTrue(File(audio.parentFile, "corrected.wav.golos").isFile)
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun invalidLegacyRenameStillRetainsItsJournalIfTheSourceChanged() = runBlocking {
        val store = SafStorage(context)
        val job = LibraryEdits.Journal("changed-rename", committed = true, promotions = mutableListOf(
            LibraryEdits.Promotion(id, audio.parent!!, audio.path, "я".repeat(130) + ".wav", store.digest(audio.path), false)))
        db.editDao().save(EditJob(job.id, Gson().toJson(job)))
        audio.appendBytes(byteArrayOf(1))
        try { library.renameRecord(id, "corrected"); fail("Changed source must retain its recovery intent") }
        catch (failure: RecordOperationRejected) { assertEquals(RecordFailure.BUSY, failure.reason) }
        assertEquals(listOf(job.id), db.editDao().jobs().map { it.id })
        assertTrue(audio.exists())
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
