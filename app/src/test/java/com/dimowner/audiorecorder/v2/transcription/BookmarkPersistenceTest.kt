package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.room.*
import com.dimowner.audiorecorder.v2.editing.*
import com.dimowner.audiorecorder.v2.library.*
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class BookmarkPersistenceTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var library: LibraryRepository
    private lateinit var files: TranscriptFiles
    private lateinit var audio: File
    private var id = 0L
    private val marks = listOf(AudioBookmark("a", 100, "начало"), AudioBookmark("b", 1200, "мысль"), AudioBookmark("c", 2500, "итог"))
    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("recording_library", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        files = TranscriptFiles(context, db)
        val prefs = mockk<PrefsV2>(relaxed = true); every { prefs.recordedRecordId } returns -1

        library = LibraryRepository(context, db, prefs)
        audio = temp.newFile("meeting.wav")
        RandomAccessFile(audio, "rw").use { out ->
            WaveFile.header(out, WaveFile.pcmFormat(1000, 1), 6000)
            repeat(3000) { out.writeShort(java.lang.Short.reverseBytes(1000.toShort()).toInt()) }
        }
        id = db.recordDao().insertRecord(RecordEntity(name = "meeting", duration = 3000, created = 1, added = 1,
            removed = Long.MAX_VALUE, path = audio.path, format = "wav", size = audio.length(), sampleRate = 1000,
            channelCount = 1, bitrate = 16000, isBookmarked = false, isWaveformProcessed = true,
            isMovedToRecycle = false, amps = intArrayOf(1, 2, 3)))
    }
    @After fun close() { db.close() }
    private fun document() = TimedTranscript.decode(File(db.transcriptDao().get(id)!!.sidecarPath).readText())
    private suspend fun populate() { marks.forEach { library.saveBookmark(id, it) } }

    @Test fun firstBookmarkCreatesAnUnrecognizedDocumentAndCanBeRediscoveredWithoutTheCache() = runBlocking {
        library.saveBookmark(id, marks[1])
        val doc = document()
        assertEquals(2, doc.version); assertFalse(doc.hasRecognition)
        assertEquals(listOf(marks[1]), doc.bookmarks)
        assertTrue(doc.tokens.isEmpty()); assertEquals("", doc.text)
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
        assertFalse(db.transcriptDao().observeStatuses().first().single().hasText)
        assertNull(files.readTimed(id))
        db.transcriptDao().delete(id); db.bookmarkDao().delete(id)
        library.reloadBookmarks(id)
        assertEquals(listOf(marks[1]), db.bookmarkDao().get(id).map { it.bookmark() })
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
    }
    @Test fun editingTimeAndDeletingAMiddleBookmarkReordersWithoutChangingIdsOrTranscript() = runBlocking {
        populate()
        library.saveBookmark(id, marks[2].copy(timeMs = 500, comment = "перенесено"))
        assertEquals(listOf("a", "c", "b"), document().bookmarks.map { it.id })
        library.deleteBookmark(id, "c")
        assertEquals(listOf("a", "b"), document().bookmarks.map { it.id })
        assertFalse(File(db.transcriptDao().get(id)!!.sidecarPath).readText().contains("\"number\""))
    }
    @Test fun updatingBookmarksWhileRecognitionRunsDoesNotOverwriteItsCheckpoint() = runBlocking {
        library.saveBookmark(id, marks[0])
        assertTrue(library.queueTranscript(id, "test", 1))
        val dao = db.transcriptDao(); val hash = document().sourceHash
        dao.start(id, hash, "test"); dao.checkpoint(id, "native checkpoint", 16000, 33)
        val timed = TimedTranscript(text = "native checkpoint", sourceHash = hash, durationMs = 3000,
            engineId = "test", completedSamples = 16000, tokens = listOf(SpeechToken(1, "▁native", 200, 400)))
        dao.alignment(id, timed.metadataJson()); dao.insertTokens(timed.tokens.rows(id))
        library.saveBookmark(id, marks[1])
        assertEquals(Transcript.RUNNING, dao.get(id)!!.state)
        assertEquals("native checkpoint", dao.get(id)!!.text)
        assertEquals(16000L, dao.get(id)!!.completedSamples)
        assertEquals(timed.tokens, dao.tokenRows(id).map { it.token() })
        assertFalse(document().hasRecognition)
        dao.complete(id, timed.text); files.ensure(id)
        assertEquals(timed.tokens, document().tokens)
        assertEquals(timed.text, document().text)
        assertEquals(marks.take(2), document().bookmarks)
        library.deleteTranscript(id)
        assertFalse(document().hasRecognition)
        assertEquals(marks.take(2), document().bookmarks)
        assertEquals(Transcript.DOCUMENT, dao.get(id)!!.state)
    }
    @Test fun bookmarksConvertLegacyTextWithoutLosingItOrDeletingTheOriginalTxt() = runBlocking {
        db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = "Старый текст"))
        files.ensure(id)
        library.saveBookmark(id, marks[0])
        assertEquals("Старый текст", document().text)
        assertEquals("Старый текст", File(temp.root, "meeting.txt").readText())
        assertEquals(Transcript.DONE, db.transcriptDao().get(id)!!.state)
    }
    @Test fun bookmarkOnlyDocumentFollowsRenameAndAStorageMove() = runBlocking {
        populate()
        assertTrue(library.renameRecord(id, "renamed"))
        assertFalse(File(temp.root, "meeting.wav.golos").exists())
        assertEquals(marks, TimedTranscript.decode(File(temp.root, "renamed.wav.golos").readText()).bookmarks)
        val destination = File(temp.newFolder("new-folder"), "renamed.wav")
        assertTrue(File(db.recordDao().getRecordById(id)!!.path).renameTo(destination))
        db.recordDao().updateLocation(id, destination.path)
        files.ensure(id)
        assertEquals(marks, document().bookmarks)
        assertEquals(destination.parent, File(db.transcriptDao().get(id)!!.sidecarPath).parent)
        assertFalse(File(temp.root, "renamed.wav.golos").exists())
    }
    @Test fun corruptedPendingSidecarIsRecoveredFromTheRowCacheWithoutDroppingBookmarks() = runBlocking {
        populate()
        val before = db.transcriptDao().get(id)!!
        File(before.sidecarPath).writeText("{partial")
        db.transcriptDao().update(before.copy(fileError = "pending"))
        files.reloadBookmarks(id)
        assertEquals(marks, document().bookmarks)
        assertEquals("", db.transcriptDao().get(id)!!.fileError)
    }
    @Test fun anUnrelatedDocumentAndChangedAudioAreNeverOverwritten() = runBlocking {
        val unrelated = File(temp.root, "meeting.wav.golos").apply { writeText("user data") }
        try { library.saveBookmark(id, marks[0]); fail() } catch (_: Exception) { }
        assertEquals("user data", unrelated.readText())
        assertTrue(db.bookmarkDao().get(id).isEmpty())
        unrelated.delete(); library.saveBookmark(id, marks[0])
        val before = document().encode()
        audio.appendText("changed")
        try { library.saveBookmark(id, marks[1]); fail() } catch (_: TranscriptFileConflict) { }
        assertEquals(before, document().encode())
    }
    @Test fun changedAudioCannotSilentlyInheritBookmarksThroughRecognition() = runBlocking {
        library.saveBookmark(id, marks[0])
        val original = document().encode()
        audio.appendText("changed")
        try { library.queueTranscript(id, "test", 1); fail() } catch (_: IllegalArgumentException) { }
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
        assertEquals(original, document().encode())
    }

    @Test fun recognitionDoesNotOverwriteAnUnrelatedBookmarkedDocumentReplacedOutsideTheApp() = runBlocking {
        library.saveBookmark(id, marks[0]); library.deleteBookmark(id, marks[0].id)
        assertTrue(library.queueTranscript(id, "test", 1))
        val hash = document().sourceHash
        db.transcriptDao().start(id, hash, "test")
        val recognized = TimedTranscript(text = "recognized", sourceHash = hash, durationMs = 3000,
            engineId = "test", completedSamples = 48000, tokens = emptyList())
        db.transcriptDao().alignment(id, recognized.metadataJson())
        db.transcriptDao().complete(id, recognized.text)
        val foreign = recognized.copy(sourceHash = "b".repeat(64), bookmarks = listOf(marks[1]))
        File(db.transcriptDao().get(id)!!.sidecarPath).writeText(foreign.encode())
        assertTrue(library.saveTranscriptFile(id) is TranscriptFileSaveResult.Conflict)
        assertEquals(foreign, document())
        assertEquals(recognized.text, db.transcriptDao().get(id)!!.text)
    }

    @Test fun committedTrimAndRestoreCarryTheMatchingBookmarksAndTheirDocument() = runBlocking {
        populate()
        library.editRecord(id, 500, AudioEditAction.KEEP_RANGE, end = 2000)
        assertEquals(1500L, db.recordDao().getRecordById(id)!!.duration)
        assertEquals(listOf(marks[1].copy(timeMs = 700)), document().bookmarks)
        assertEquals(document(), files.readDocument(id))
        library.editRecord(id, 0, AudioEditAction.RESTORE)
        assertEquals(3000L, db.recordDao().getRecordById(id)!!.duration)
        assertEquals(marks, document().bookmarks)
        assertFalse(document().hasRecognition)
    }
    @Test fun splittingPublishesAnIndependentDocumentForEachPart() = runBlocking {
        populate()
        val ids = library.editRecord(id, 1500, AudioEditAction.SPLIT)
        assertEquals(2, ids.size)
        assertEquals(marks.take(2), files.readDocument(ids[0])!!.bookmarks)
        assertEquals(listOf(marks[2].copy(timeMs = 1000)), files.readDocument(ids[1])!!.bookmarks)
        assertEquals(document(), files.readDocument(ids[0]))
    }
    @Test fun anEditFailureBeforeCommitRetainsTheOriginalAudioAndBookmarkDocument() = runBlocking {
        populate()
        val before = File(db.transcriptDao().get(id)!!.sidecarPath).readText()
        try { library.editRecord(id, 500, AudioEditAction.KEEP_RANGE, end = 2000, onCommit = { throw java.io.IOException("stop") }); fail() }
        catch (_: java.io.IOException) { }
        assertTrue(audio.exists())
        assertEquals(before, File(db.transcriptDao().get(id)!!.sidecarPath).readText())
        assertEquals(marks, document().bookmarks)
    }
    @Test fun legacyDocumentIsReadableAndMigratesOnTheNextBookmarkWrite() = runBlocking {
        val hash = SafStorage(ApplicationProvider.getApplicationContext()).digest(audio.path)
        val legacy = File(temp.root, "meeting.golos.json").apply {
            writeText(TimedTranscript(text = "Старый текст", sourceHash = hash, durationMs = 3000,
                engineId = "test", completedSamples = 48000, tokens = listOf(SpeechToken(1, "▁Старый", 100, 200))).encode())
        }
        library.reloadBookmarks(id)
        assertEquals("Старый текст", files.readTimed(id)!!.text)
        library.saveBookmark(id, marks[0])
        assertEquals("meeting.wav.golos", File(db.transcriptDao().get(id)!!.sidecarPath).name)
        assertFalse(legacy.exists()); assertEquals(marks.take(1), document().bookmarks)
        assertEquals("Старый текст", document().text)
    }
    @Test fun fullAudioNamesDisambiguateTwoFormatsWithTheSameStem() = runBlocking {
        val other = File(temp.root, "meeting.m4a").apply { writeText("other audio") }
        val otherId = db.recordDao().insertRecord(db.recordDao().getRecordById(id)!!.copy(id = 0,
            path = other.path, format = "m4a", size = other.length()))
        library.saveBookmark(id, marks[0]); library.saveBookmark(otherId, marks[1])
        assertEquals("meeting.wav.golos", File(db.transcriptDao().get(id)!!.sidecarPath).name)
        assertEquals("meeting.m4a.golos", File(db.transcriptDao().get(otherId)!!.sidecarPath).name)
        assertEquals(listOf(marks[0]), files.readDocument(id)!!.bookmarks)
        assertEquals(listOf(marks[1]), files.readDocument(otherId)!!.bookmarks)
    }
    @Test fun committedDeleteAndSplitPreserveTimedTokensAsWellAsBookmarks() = runBlocking {
        populate()
        val doc = document().copy(text = "Один два три", engineId = "test", completedSamples = 48000,
            tokens = listOf(SpeechToken(1, "▁Один", 100, 400), SpeechToken(2, "▁два", 1200, 1600), SpeechToken(3, "▁три", 2200, 2800)))
        val row = db.transcriptDao().get(id)!!
        db.transcriptDao().update(row.copy(state = Transcript.DONE, text = doc.text, alignmentJson = doc.metadataJson(), fileError = "pending"))
        db.transcriptDao().insertTokens(doc.tokens.rows(id)); files.ensure(id)
        val timeline = listOf(AudioSegment(0, 1000), AudioSegment(2000, 3000))
        library.editRecord(id, 0, AudioEditAction.KEEP_RANGE, end = 2000, segments = AudioSegments.encode(timeline))
        assertEquals("Один три", files.readTimed(id)!!.text)
        assertEquals(1200L, files.readTimed(id)!!.tokens.last().startMs)
        val ids = library.editRecord(id, 1000, AudioEditAction.SPLIT, splitNames = listOf("one.wav", "two.wav"))
        assertEquals("Один", files.readTimed(ids[0])!!.text)
        assertEquals("три", files.readTimed(ids[1])!!.text)
        assertEquals(200L, files.readTimed(ids[1])!!.tokens.single().startMs)
        assertTrue(File(temp.root, "one.wav.golos").exists()); assertTrue(File(temp.root, "two.wav.golos").exists())
    }

    @Test fun futureOwnedDocumentCannotBeOverwrittenByAnOldApp() = runBlocking {
        populate()
        val path = File(db.transcriptDao().get(id)!!.sidecarPath)
        val future = path.readText().replace("\"version\":2", "\"version\":3")
        path.writeText(future)
        assertTrue(library.saveTranscriptFile(id) is TranscriptFileSaveResult.Conflict)
        assertTrue(library.saveTranscriptFile(id) is TranscriptFileSaveResult.Conflict)
        try { library.saveBookmark(id, AudioBookmark("new", 700)); fail() } catch (_: TranscriptFileConflict) { }
        assertEquals(future, path.readText())
    }

    @Test fun changedAudioCannotSilentlyInheritTheOldDocumentThroughAnEdit() = runBlocking {
        populate()
        val before = document().encode()
        audio.appendText("external change")
        try { library.editRecord(id, 500, AudioEditAction.KEEP_RANGE, end = 2000); fail() }
        catch (_: IllegalArgumentException) { }
        assertEquals(before, document().encode())
        assertTrue(audio.exists()); assertNull(db.editDao().origin(id))
    }

    @Test fun batchChangesOnlySelectedIdsAndPreservesAConcurrentAddition() = runBlocking {
        populate()
        val patch = BookmarkBatch(marks.take(2), comments = mapOf("a" to "one", "b" to "two"))
        val added = AudioBookmark("concurrent", 2800, "new")
        library.saveBookmark(id, added)
        val result = library.applyBookmarkBatch(id, patch)
        assertEquals(2, result.changed); assertFalse(result.documentPending)
        assertEquals(listOf(marks[0].copy(comment = "one"), marks[1].copy(comment = "two"), marks[2], added), document().bookmarks)
        val deleted = library.applyBookmarkBatch(id, BookmarkBatch(document().bookmarks.take(2), deleteIds = setOf("a", "b")))
        assertEquals(2, deleted.changed)
        assertEquals(listOf(marks[2], added), document().bookmarks)
        assertTrue(audio.exists())
    }
    @Test fun aStaleBatchNeverPartiallyChangesOtherSelectedBookmarks() = runBlocking {
        populate()
        val patch = BookmarkBatch(marks, comments = marks.associate { it.id to "replace" })
        library.saveBookmark(id, marks[1].copy(comment = "external edit"))
        val before = document()
        try { library.applyBookmarkBatch(id, patch); fail() } catch (_: BookmarkChangedException) { }
        assertEquals(before, document())
        library.deleteBookmark(id, "b")
        try { library.applyBookmarkBatch(id, patch); fail() } catch (_: BookmarkChangedException) { }
        assertEquals(listOf("a", "c"), document().bookmarks.map { it.id })
    }
    private fun recognizedDocument(): TimedTranscript {
        val hash = SafStorage(ApplicationProvider.getApplicationContext()).digest(audio.path)
        val doc = TimedTranscript(text = "Первая мысль. Другая фраза.", sourceHash = hash, durationMs = 3000,
            engineId = "test", completedSamples = 48000, tokens = listOf(
                SpeechToken(1, "▁Первая", 100, 200), SpeechToken(2, "▁мысль.", 250, 500),
                SpeechToken(3, "▁Другая", 2000, 2100), SpeechToken(4, "▁фраза.", 2200, 2400)))
        db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = doc.text, progress = 100,
            sourceHash = hash, alignmentJson = doc.metadataJson()))
        db.transcriptDao().insertTokens(doc.tokens.rows(id)); files.ensure(id)
        return doc
    }
    @Test fun automaticCreationAndBatchFillPreserveAudioTokensAndManualDescriptions() = runBlocking {
        val recognized = recognizedDocument(); val bytes = audio.readBytes()
        library.createBookmark(id, AudioBookmark("quick", 150), automatic = true)
        library.createBookmark(id, AudioBookmark("blank", 2250))
        library.createBookmark(id, AudioBookmark("manual", 2200, "ручной текст"))
        assertEquals("Первая мысль.", document().bookmarks.first().comment)
        val ids = document().bookmarks.map { it.id }.toSet()
        val first = library.prepareBookmarkCaptions(id, ids)!!
        assertEquals(setOf("blank"), first.comments.keys)
        assertEquals(0, first.overwriteCount)
        library.applyBookmarkBatch(id, first)
        assertEquals("ручной текст", document().bookmarks.first { it.id == "manual" }.comment)
        val second = library.prepareBookmarkCaptions(id, ids)!!
        assertEquals(3, second.overwriteCount)
        library.applyBookmarkBatch(id, second)
        assertEquals("Другая фраза.", document().bookmarks.first { it.id == "manual" }.comment)
        assertEquals(recognized.tokens, document().tokens); assertEquals(recognized.text, document().text)
        assertArrayEquals(bytes, audio.readBytes())
    }
    @Test fun confirmedAutomaticPlanRejectsAnExternallyChangedTranscript() = runBlocking {
        val recognized = recognizedDocument()
        library.createBookmark(id, AudioBookmark("target", 200, "keep"))
        val plan = library.prepareBookmarkCaptions(id, setOf("target"))!!
        val updated = document().copy(text = "Другой текст", tokens = recognized.tokens.map { it.copy(startMs = it.startMs + 1) })
        File(db.transcriptDao().get(id)!!.sidecarPath).writeText(updated.encode())
        try { library.applyBookmarkBatch(id, plan); fail() } catch (_: BookmarkChangedException) { }
        assertEquals("keep", db.bookmarkDao().get(id).single().comment)
        assertEquals(updated, document())
    }

    @Test fun batchMergesFreshExternalBookmarksAndRejectsExternalEditsToItsTargets() = runBlocking {
        populate()
        val patch = BookmarkBatch(marks.take(1), comments = mapOf("a" to "updated"))
        val external = AudioBookmark("external", 2700, "from another app")
        val path = File(db.transcriptDao().get(id)!!.sidecarPath)
        path.writeText(document().copy(bookmarks = marks + external).encode())
        library.applyBookmarkBatch(id, patch)
        assertEquals(external, document().bookmarks.last())
        val current = document().bookmarks
        val next = BookmarkBatch(current.take(1), comments = mapOf("a" to "stale update"))
        val changed = current.map { if (it.id == "a") it.copy(comment = "external edit") else it }
        path.writeText(document().copy(bookmarks = changed).encode())
        try { library.applyBookmarkBatch(id, next); fail() } catch (_: BookmarkChangedException) { }
        assertEquals(changed, document().bookmarks)
    }
    @Test fun creatingABookmarkDiscoversAnExternallyAddedDocumentWithoutDroppingItsMarks() = runBlocking {
        val hash = SafStorage(ApplicationProvider.getApplicationContext()).digest(audio.path)
        val external = TimedTranscript(text = "", sourceHash = hash, durationMs = 3000, engineId = "", completedSamples = 0,
            tokens = emptyList(), bookmarks = marks)
        File(temp.root, "meeting.wav.golos").writeText(external.encode())
        val added = AudioBookmark("new", 2800, "inside app")
        library.createBookmark(id, added)
        assertEquals(marks + added, document().bookmarks)
    }

    @Test fun cancellationAtThePublicationBoundaryChangesNeitherTheCacheNorDocument() = runBlocking {
        populate(); val before = document()
        try {
            files.updateBookmarks(id, marks.map { it.copy(comment = "cancelled") }, beforeCommit = { throw kotlinx.coroutines.CancellationException("stop") })
            fail()
        } catch (_: kotlinx.coroutines.CancellationException) { }
        assertEquals(before, document()); assertEquals(marks, db.bookmarkDao().get(id).map { it.bookmark() })
    }

}
