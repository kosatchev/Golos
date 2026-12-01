package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.RecordFailure
import com.dimowner.audiorecorder.v2.data.RecordOperationRejected
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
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
class TranscriptPersistenceTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var files: TranscriptFiles
    private lateinit var library: LibraryRepository
    private lateinit var audio: File
    private var id = 0L
    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        audio = temporary.newFile("meeting.wav").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        id = db.recordDao().insertRecord(RecordEntity(name = "meeting", duration = 1000, created = 1, added = 1,
            removed = Long.MAX_VALUE, path = audio.path, format = "wav", size = audio.length(), sampleRate = 16000,
            channelCount = 1, bitrate = 0, isBookmarked = true, isWaveformProcessed = false,
            isMovedToRecycle = false, amps = intArrayOf(), description = "Keep note"))
        files = TranscriptFiles(context, db)
        val prefs = mockk<PrefsV2>(relaxed = true)
        every { prefs.recordedRecordId } returns -1


        library = LibraryRepository(context, db, prefs)
    }
    @After fun close() { db.close() }
    private fun completed() { db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = "Привет, world!", progress = 100)) }

    @Test fun cancellationRetainsCheckpointAndRejectsLateCompletion() {
        val dao = db.transcriptDao()
        dao.save(Transcript(id))
        assertEquals(1, dao.start(id, "hash"))
        dao.checkpoint(id, "Начало", 16000, 25)
        dao.cancel(id)
        assertEquals(0, dao.complete(id, "Too late"))
        dao.recover()
        assertEquals(Transcript.CANCELLED, dao.get(id)!!.state)
        assertEquals("Начало", dao.get(id)!!.text)
        assertEquals(16000L, dao.get(id)!!.completedSamples)
    }
    @Test fun changingEngineResetsCheckpointEvenForIdenticalSourceBytes() {
        val dao = db.transcriptDao()
        dao.save(Transcript(id, text = "partial", completedSamples = 8000, progress = 50,
            sourceHash = "same", engineId = "different-model", audioDurationMs = 1000))
        assertEquals(1, dao.start(id, "same"))
        val started = dao.get(id)!!
        assertEquals("", started.text)
        assertEquals(0L, started.completedSamples)
        assertEquals(RecognitionModel.bundled.id, started.engineId)
        assertEquals(1000L, started.audioDurationMs)
    }
    @Test fun recoveryKeepsMatchingCheckpointAndResetsChangedAudio() {
        val dao = db.transcriptDao()
        dao.save(Transcript(id, state = Transcript.RUNNING, text = "Checkpoint", completedSamples = 16000, sourceHash = "old"))
        dao.recover(); dao.start(id, "old")
        assertEquals("Checkpoint", dao.get(id)!!.text)
        dao.recover(); dao.start(id, "new")
        assertEquals("", dao.get(id)!!.text)
        assertEquals(0L, dao.get(id)!!.completedSamples)
    }
    @Test fun failureBeforeOpeningAudioDoesNotLeaveAnEndlessQueue() {
        val dao = db.transcriptDao()
        dao.save(Transcript(id))
        dao.fail(id, "Audio unavailable")
        assertTrue(dao.pending().isEmpty())
        assertEquals(Transcript.FAILED, dao.get(id)!!.state)
        dao.cancelAll()
        assertEquals(Transcript.FAILED, dao.get(id)!!.state)
    }
    private fun timed(): TimedTranscript {
        val hash = audio.inputStream().use { java.security.MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { b -> "%02x".format(b) } }
        return TimedTranscript(text = "Привет", sourceHash = hash, durationMs = 1000,
            engineId = "test", completedSamples = 16000, tokens = listOf(SpeechToken(7,"▁Привет",100,140)))
    }
    private fun saveTimed(doc: TimedTranscript = timed()) {
        db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = doc.text,
            sourceHash = doc.sourceHash, alignmentJson = doc.encode(), audioDurationMs = 1000))
    }
    @Test fun canonicalDocumentRenamesWithAudioAndRetainsExactTokens() = runBlocking {
        val doc = timed(); saveTimed(doc); files.ensure(id)
        assertFalse(File(temporary.root, "meeting.txt").exists())
        assertTrue(library.renameRecord(id, "renamed"))
        assertFalse(File(temporary.root, "meeting.wav.golos").exists())
        assertEquals(doc, TimedTranscript.decode(File(temporary.root,"renamed.wav.golos").readText()))
        assertEquals(doc, files.readTimed(id))
    }
    @Test fun editedDocumentMovesWithAudioWithoutLosingItsChanges() {
        val doc = timed(); saveTimed(doc); files.ensure(id)
        val edited = doc.copy(text = "Исправлено")
        File(temporary.root,"meeting.wav.golos").writeText(edited.encode())
        val target = File(temporary.newFolder("timed-category"), audio.name)
        assertTrue(audio.renameTo(target)); db.recordDao().updateLocation(id,target.path)
        files.ensure(id)
        assertEquals(edited, TimedTranscript.decode(File(target.parentFile,"meeting.wav.golos").readText()))
        assertFalse(File(temporary.root,"meeting.wav.golos").exists())
    }
    @Test fun upgradingToTimedDocumentKeepsAnExistingLegacyTxt() {
        completed(); files.ensure(id)
        val old = db.transcriptDao().get(id)!!
        val doc = timed()
        db.transcriptDao().update(old.copy(text=doc.text, sourceHash=doc.sourceHash, alignmentJson=doc.encode()))
        files.ensure(id)
        assertTrue(File(temporary.root,"meeting.txt").exists())
        assertEquals(doc, files.readTimed(id))
    }

    @Test fun deletedRecognitionCannotReturnFromTheTxtRetainedDuringAnUpgrade() = runBlocking {
        completed(); files.ensure(id)
        val legacy = File(temporary.root, "meeting.txt")
        val originalText = legacy.readText()
        val doc = timed()
        db.transcriptDao().update(db.transcriptDao().get(id)!!.copy(text = doc.text,
            sourceHash = doc.sourceHash, alignmentJson = doc.encode(), phase = "saving"))
        files.ensure(id)
        library.deleteTranscript(id)
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
        assertEquals("", files.read(id))
        assertNull(files.readTimed(id))
        assertFalse(library.discoverTranscriptFile(id))
        assertEquals(originalText, legacy.readText())
        // The canonical marker also wins when discovery has to rebuild the cached row.
        db.transcriptDao().delete(id)
        assertTrue(library.discoverTranscriptFile(id))
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
        assertEquals("", files.read(id))
        assertNull(files.readTimed(id))
        assertTrue(db.transcriptDao().tokenRows(id).isEmpty())
    }

    @Test fun deletingLegacyTextRetainsItsFileAndAnEmptyCanonicalDocument() = runBlocking {
        completed(); files.ensure(id)
        val legacy = File(temporary.root, "meeting.txt")
        library.deleteTranscript(id)
        assertEquals("Привет, world!", legacy.readText())
        val document = TimedTranscript.decode(File(temporary.root, "meeting.wav.golos").readText())
        assertFalse(document.hasRecognition)
        assertTrue(document.bookmarks.isEmpty())
        assertEquals(0L, db.transcriptDao().get(id)!!.completedSamples)
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
    }

    @Test fun staleOwnedRecognitionCanBeClearedAfterTheAudioChanges() = runBlocking {
        saveTimed(); files.ensure(id)
        audio.writeBytes(byteArrayOf(4, 5, 6))
        library.deleteTranscript(id)
        assertFalse(files.readDocument(id)!!.hasRecognition)
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
        assertTrue(db.transcriptDao().tokenRows(id).isEmpty())
    }

    @Test fun deletingTextDoesNotOverwriteAnUnrelatedCanonicalDocument() = runBlocking {
        completed(); files.ensure(id)
        val foreign = File(temporary.root, "meeting.wav.golos").apply {
            writeText(timed().copy(sourceHash = "a".repeat(64)).encode())
        }
        val before = foreign.readText()
        val row = db.transcriptDao().get(id)
        try { library.deleteTranscript(id); fail("An unrelated document must be retained") }
        catch (_: TranscriptFileConflict) { }
        assertEquals(before, foreign.readText())
        assertEquals(row, db.transcriptDao().get(id))
    }

    @Test fun clearingTextPreservesBookmarksEditedOutsideTheApp() = runBlocking {
        val doc = timed(); saveTimed(doc); files.ensure(id)
        val mark = AudioBookmark("external", 350, "External change")
        File(temporary.root, "meeting.wav.golos").writeText(doc.copy(bookmarks = listOf(mark)).encode())
        assertTrue(db.bookmarkDao().get(id).isEmpty())
        library.deleteTranscript(id)
        val cleared = files.readDocument(id)!!
        assertFalse(cleared.hasRecognition)
        assertEquals(listOf(mark), cleared.bookmarks)
        assertEquals(listOf(mark), db.bookmarkDao().get(id).map { it.bookmark() })
    }

    @Test fun clearingTextKeepsAnUnpublishedBookmarkPatchInsteadOfTheOlderFile() = runBlocking {
        val doc = timed(); saveTimed(doc); files.ensure(id)
        val mark = AudioBookmark("pending", 450, "Pending change")
        db.bookmarkDao().replace(id, listOf(mark))
        val row = db.transcriptDao().get(id)!!
        db.transcriptDao().fileState(id, row.sidecarPath, "", "Pending")
        library.deleteTranscript(id)
        assertFalse(files.readDocument(id)!!.hasRecognition)
        assertEquals(listOf(mark), files.readDocument(id)!!.bookmarks)
        assertEquals(listOf(mark), db.bookmarkDao().get(id).map { it.bookmark() })
    }

    @Test fun clearingLegacyJsonTextPreservesExternalBookmarksInTheCanonicalDocument() = runBlocking {
        val doc = timed(); saveTimed(doc)
        val mark = AudioBookmark("legacy", 550, "External legacy change")
        val legacy = File(temporary.root, "meeting.golos.json").apply {
            writeText(doc.copy(bookmarks = listOf(mark)).encode())
        }
        db.transcriptDao().update(db.transcriptDao().get(id)!!.copy(sidecarPath = legacy.path))
        library.deleteTranscript(id)
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
        assertFalse(files.readDocument(id)!!.hasRecognition)
        assertEquals(listOf(mark), files.readDocument(id)!!.bookmarks)
        assertTrue(File(temporary.root, "meeting.wav.golos").exists())
    }

    @Test fun clearingStaleTextCannotDiscardBookmarksFromThePreviousAudio() = runBlocking {
        val doc = timed(); saveTimed(doc); files.ensure(id)
        val sidecar = File(temporary.root, "meeting.wav.golos")
        sidecar.writeText(doc.copy(bookmarks = listOf(AudioBookmark("old-audio", 250))).encode())
        val before = sidecar.readText()
        audio.writeBytes(byteArrayOf(4, 5, 6))
        try { library.deleteTranscript(id); fail("Unmatched bookmarks must be retained") }
        catch (_: TranscriptFileConflict) { }
        assertEquals(before, sidecar.readText())
        assertEquals(Transcript.DONE, db.transcriptDao().get(id)!!.state)
    }
    @Test fun unrelatedCanonicalDocumentIsNotOverwritten() {
        val doc=timed(); saveTimed(doc)
        val unrelated = File(temporary.root,"meeting.wav.golos").apply { writeText("user data") }
        assertThrows(TranscriptFileConflict::class.java) { files.ensure(id) }
        assertEquals("user data", unrelated.readText())
    }
    @Test fun modifiedAudioCannotDisplayTheOldTimedTrack() {
        saveTimed(); files.ensure(id)
        audio.writeText("different audio")
        assertNull(files.readTimed(id))
    }

    private fun assertSourceChanged(read: () -> Unit) {
        val error = assertThrows(RecordOperationRejected::class.java) { read() }
        assertEquals(RecordFailure.SOURCE_CHANGED, error.reason)
    }

    @Test fun changedAudioCannotReturnOldTextFromTheCanonicalDocument() {
        val doc = timed(); saveTimed(doc); files.ensure(id)
        val sidecar = File(temporary.root, "meeting.wav.golos")
        val row = db.transcriptDao().get(id)
        val bytes = sidecar.readBytes()
        audio.writeText("replacement audio")
        assertSourceChanged { files.read(id) }
        assertEquals(row, db.transcriptDao().get(id))
        assertArrayEquals(bytes, sidecar.readBytes())
    }

    @Test fun aMissingSidecarUsesCachedTextOnlyForTheMatchingAudio() {
        val doc = timed(); saveTimed(doc); files.ensure(id)
        assertTrue(File(temporary.root, "meeting.wav.golos").delete())
        assertEquals(doc.text, files.read(id))
        audio.writeText("replacement audio")
        assertSourceChanged { files.read(id) }
    }

    @Test fun aForeignSidecarIsNotReplacedByTheOtherwiseValidCachedText() {
        val doc = timed(); saveTimed(doc); files.ensure(id)
        File(temporary.root, "meeting.wav.golos").writeText(doc.copy(sourceHash = "b".repeat(64)).encode())
        assertSourceChanged { files.read(id) }
    }

    @Test fun aFreshMatchingSidecarCanReplaceTheOutdatedCacheOnRead() {
        val original = timed(); saveTimed(original); files.ensure(id)
        audio.writeText("new audio")
        val fresh = timed().copy(text = "Текст нового аудио")
        File(temporary.root, "meeting.wav.golos").writeText(fresh.encode())
        assertEquals(fresh.text, files.read(id))
        assertEquals(original.text, db.transcriptDao().get(id)!!.text)
    }

    @Test fun aKnownLegacyTxtIdentityIsCheckedBeforeReadingText() {
        completed()
        db.transcriptDao().update(db.transcriptDao().get(id)!!.copy(sourceHash = timed().sourceHash))
        files.ensure(id)
        audio.writeText("new audio")
        assertSourceChanged { files.read(id) }
    }

    @Test fun unchangedAudioExportsTheMatchingPlaintextPair() = runBlocking {
        val doc = timed(); saveTimed(doc); files.ensure(id)
        val snapshot = library.prepareExport(id, File(temporary.root, "export"))
        assertArrayEquals(audio.readBytes(), snapshot.audio.readBytes())
        assertEquals(doc.text, snapshot.text!!.readText())
    }

    @Test fun replacedAudioCannotBeExportedWithThePreviousPlaintext() = runBlocking {
        val doc = timed(); saveTimed(doc); files.ensure(id)
        audio.writeText("replacement audio")
        try {
            library.prepareExport(id, File(temporary.root, "export"))
            fail("Mismatched audio and transcript must not be exported")
        } catch (error: RecordOperationRejected) { assertEquals(RecordFailure.SOURCE_CHANGED, error.reason) }
        assertEquals(doc.text, db.transcriptDao().get(id)!!.text)
        assertEquals(doc, TimedTranscript.decode(File(temporary.root, "meeting.wav.golos").readText()))
    }

    @Test fun changedAudioCannotPublishAnOldCachedDocument() {
        saveTimed()
        audio.writeText("replacement audio")
        assertSourceChanged { files.ensure(id) }
        assertFalse(File(temporary.root, "meeting.wav.golos").exists())
    }

    @Test fun changedAudioCannotPublishAKnownLegacyCheckpointBeforeItsFirstSave() {
        completed()
        db.transcriptDao().update(db.transcriptDao().get(id)!!.copy(sourceHash = timed().sourceHash, phase = "saving"))
        audio.writeText("replacement audio")
        assertSourceChanged { files.ensure(id) }
        assertFalse(File(temporary.root, "meeting.txt").exists())
    }

    @Test fun explicitlyKeepingATxtBindsItToTheCurrentAudio() {
        completed()
        val existing = temporary.newFile("meeting.txt").apply { writeText("Chosen text") }
        files.keepExisting(id, existing.path)
        assertEquals(timed().sourceHash, db.transcriptDao().get(id)!!.sourceHash)
        assertEquals("Chosen text", files.read(id))
        audio.writeText("replacement audio")
        assertSourceChanged { files.read(id) }
    }

    @Test fun savesUtf8BesideAudioAndRenamesBothWithoutLosingMetadata() = runBlocking {
        completed(); files.ensure(id)
        assertEquals("Привет, world!", File(temporary.root, "meeting.txt").readText())
        assertTrue(library.renameRecord(id, "Переименовано"))
        assertTrue(File(temporary.root, "Переименовано.wav").exists())
        assertEquals("Привет, world!", File(temporary.root, "Переименовано.txt").readText())
        assertFalse(File(temporary.root, "meeting.txt").exists())
        assertTrue(db.recordDao().getRecordById(id)!!.isBookmarked)
        assertEquals("Keep note", db.recordDao().getRecordById(id)!!.description)
        assertEquals("Привет, world!", files.read(id))
    }
    @Test fun refusesToOverwriteAnUnrelatedTxtAndRetainsTranscriptInDatabase() {
        completed()
        val userText = temporary.newFile("meeting.txt").apply { writeText("User text") }
        assertThrows(Exception::class.java) { files.ensure(id) }
        assertEquals("User text", userText.readText())
        assertEquals("Привет, world!", files.read(id))
    }
    @Test fun retryOffersTheExistingTxtAndKeepingItLinksReadsAndRenamesWithAudio() = runBlocking {
        completed()
        val existing = temporary.newFile("meeting.txt").apply { writeText("Текст из существующего файла") }
        val conflict = library.saveTranscriptFile(id) as TranscriptFileSaveResult.Conflict
        assertEquals(existing.path, conflict.path)
        assertEquals("Текст из существующего файла", existing.readText())
        assertEquals("Привет, world!", files.read(id))
        assertEquals(TranscriptFileSaveResult.Saved, library.keepExistingTranscriptFile(id, conflict.path))
        assertEquals("Текст из существующего файла", files.read(id))
        assertEquals("Текст из существующего файла", db.transcriptDao().get(id)!!.text)
        assertTrue(library.renameRecord(id, "Существующий текст"))
        assertFalse(existing.exists())
        assertTrue(File(temporary.root, "Существующий текст.wav").exists())
        assertEquals("Текст из существующего файла", File(temporary.root, "Существующий текст.txt").readText())
        assertEquals("Текст из существующего файла", files.read(id))
    }
    @Test fun audioRenameCollisionRollsBackTxtName() = runBlocking {
        completed(); files.ensure(id)
        temporary.newFile("occupied.wav").writeText("Unrelated")
        try { library.renameRecord(id, "occupied"); fail("Must reject collision") }
        catch (failure: com.dimowner.audiorecorder.v2.data.RecordOperationRejected) {
            assertEquals(com.dimowner.audiorecorder.v2.data.RecordFailure.NAME_CONFLICT, failure.reason)
        }
        assertTrue(audio.exists())
        assertTrue(File(temporary.root, "meeting.txt").exists())
        assertFalse(File(temporary.root, "occupied.txt").exists())
        assertEquals("meeting", db.recordDao().getRecordById(id)!!.name)
        assertEquals("Привет, world!", files.read(id))
    }
    @Test fun permanentDeleteRemovesBothFilesAndTranscriptRow() = runBlocking {
        completed(); files.ensure(id)
        assertTrue(library.deleteRecord(id))
        assertFalse(audio.exists())
        assertFalse(File(temporary.root, "meeting.txt").exists())
        assertNull(db.transcriptDao().get(id))
    }
    @Test fun movingAudioCarriesTheEditedSidecarAndRemovesItsOldCopy() {
        completed(); files.ensure(id)
        File(temporary.root, "meeting.txt").writeText("Edited outside the app")
        val destination = File(temporary.newFolder("category"), "meeting.wav")
        assertTrue(audio.renameTo(destination))
        db.recordDao().updateLocation(id, destination.path)
        files.ensure(id)
        assertFalse(File(temporary.root, "meeting.txt").exists())
        assertEquals("Edited outside the app", File(destination.parentFile, "meeting.txt").readText())
        assertEquals("Edited outside the app", files.read(id))
        assertEquals("", db.transcriptDao().get(id)!!.previousSidecarPath)
    }

    private fun oversized(file: File) {
        java.io.RandomAccessFile(file, "rw").use { it.setLength(TranscriptInput.MAX_BYTES + 1) }
    }

    @Test fun oversizedDiscoveredDocumentsAreRejectedWithoutChangingAudioOrRoom() {
        val sidecar = File(audio.path + ".golos"); oversized(sidecar)
        assertThrows(TranscriptInputTooLarge::class.java) {
            files.discover(id, audio.name, listOf(com.dimowner.audiorecorder.v2.library.LibraryDocument(
                sidecar.path, sidecar.name, TimedTranscript.MIME_TYPE, sidecar.length(), 1)))
        }
        assertNull(db.transcriptDao().get(id))
        assertEquals(TranscriptInput.MAX_BYTES + 1, sidecar.length())
        assertArrayEquals(byteArrayOf(1, 2, 3), audio.readBytes())
    }

    @Test fun oversizedDiscoveredLegacyTextIsAlsoRetainedWithoutRegistration() {
        val sidecar = File(temporary.root, "meeting.txt"); oversized(sidecar)
        assertThrows(TranscriptInputTooLarge::class.java) {
            files.discover(id, audio.name, listOf(com.dimowner.audiorecorder.v2.library.LibraryDocument(
                sidecar.path, sidecar.name, "text/plain", sidecar.length(), 1)))
        }
        assertNull(db.transcriptDao().get(id))
        assertEquals(TranscriptInput.MAX_BYTES + 1, sidecar.length())
    }

    @Test fun anOversizedExternalChangeKeepsTheVerifiedCachedTranscriptReadable() {
        val doc = timed(); saveTimed(doc); files.ensure(id)
        val sidecar = File(audio.path + ".golos"); oversized(sidecar)
        assertEquals(doc.text, files.read(id))
        assertEquals(doc, files.readTimed(id))
        assertEquals(doc.text, db.transcriptDao().get(id)!!.text)
        assertEquals(TranscriptInput.MAX_BYTES + 1, sidecar.length())
        assertArrayEquals(byteArrayOf(1, 2, 3), audio.readBytes())
    }

}
