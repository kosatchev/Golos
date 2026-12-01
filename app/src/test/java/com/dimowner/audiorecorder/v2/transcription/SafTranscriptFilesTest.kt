package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.library.LibraryEntry
import com.dimowner.audiorecorder.v2.library.SafStorage
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class SafTranscriptFilesTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var files: TranscriptFiles
    private lateinit var category: File
    private lateinit var context: Context
    private lateinit var provider: FilesProvider
    private var id = 0L
    private val tree = DocumentsContract.buildTreeDocumentUri("transcript.documents", "root")
    private val nestedTree = DocumentsContract.buildTreeDocumentUri("transcript.documents", "root/category")
    private fun uri(document: String, grant: Uri = tree) = DocumentsContract.buildDocumentUriUsingTree(grant, document).toString()

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        provider = FilesProvider().apply { root = temporary.root }
        provider.attachInfo(context, ProviderInfo().apply {
            authority = "transcript.documents"; exported = true; grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = "android.permission.MANAGE_DOCUMENTS"
        })
        ShadowContentResolver.registerProviderInternal("transcript.documents", provider)
        category = temporary.newFolder("category")
        File(category, "speech.wav").writeBytes(byteArrayOf(1, 2, 3))
        id = db.recordDao().insertRecord(RecordEntity(name = "Speech", path = uri("root/category/speech.wav"), duration = 1000,
            created = 1, added = 1, removed = Long.MAX_VALUE, format = "wav", size = 3, sampleRate = 16000,
            channelCount = 1, bitrate = 0, isBookmarked = false, isWaveformProcessed = false,
            isMovedToRecycle = false, amps = intArrayOf()))
        db.libraryDao().save(LibraryEntry(id, tree.toString(), uri("root/category"), "category",
            documentUri = uri("root/category/speech.wav"), state = LibraryEntry.READY))
        db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = "Привет, мир!", progress = 100))
        files = TranscriptFiles(context, db)
    }

    @After fun close() { db.close() }

    private fun document(): TimedTranscript {
        val audio = File(category, "speech.wav")
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(audio.readBytes())
            .joinToString("") { "%02x".format(it) }
        return TimedTranscript(text="Привет", sourceHash=hash, durationMs=1000, engineId="test",
            completedSamples=16000, tokens=listOf(SpeechToken(1,"▁Привет",100,140)))
    }

    private fun library(): com.dimowner.audiorecorder.v2.library.LibraryRepository {
        val prefs = io.mockk.mockk<com.dimowner.audiorecorder.v2.data.PrefsV2>(relaxed = true)
        io.mockk.every { prefs.recordedRecordId } returns -1L
        return com.dimowner.audiorecorder.v2.library.LibraryRepository(context, db, prefs)
    }

    @Test fun deletingRecognitionSuppressesLegacyTxtThroughOpaqueDocumentUris() = kotlinx.coroutines.runBlocking {
        files.ensure(id)
        val legacy = File(category, "speech.txt")
        val original = legacy.readText()
        val doc = document()
        db.transcriptDao().update(db.transcriptDao().get(id)!!.copy(text = doc.text,
            sourceHash = doc.sourceHash, alignmentJson = doc.encode(), phase = "saving"))
        files.ensure(id)
        library().deleteTranscript(id)
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
        assertTrue(db.transcriptDao().get(id)!!.sidecarPath.endsWith("opaque-subtitle"))
        assertFalse(files.readDocument(id)!!.hasRecognition)
        assertEquals(original, legacy.readText())
        db.transcriptDao().delete(id)
        assertTrue(library().discoverTranscriptFile(id))
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
        assertEquals("", files.read(id))
        assertNull(files.readTimed(id))
    }

    @Test fun interruptedTextDeletionRetriesTheEmptyDocumentInsteadOfRestoringRecognition() = kotlinx.coroutines.runBlocking {
        files.ensure(id)
        val legacy = File(category, "speech.txt")
        val original = legacy.readText()
        val doc = document()
        db.transcriptDao().update(db.transcriptDao().get(id)!!.copy(text = doc.text,
            sourceHash = doc.sourceHash, alignmentJson = doc.metadataJson()))
        db.transcriptDao().insertTokens(doc.tokens.rows(id))
        provider.failWrites = true
        try { library().deleteTranscript(id); fail("Provider failure must be reported") }
        catch (_: java.io.IOException) { }
        assertEquals(Transcript.DOCUMENT, db.transcriptDao().get(id)!!.state)
        assertTrue(db.transcriptDao().get(id)!!.fileError.isNotEmpty())
        assertTrue(db.transcriptDao().tokenRows(id).isEmpty())
        assertEquals("", files.read(id))
        assertEquals(original, legacy.readText())
        provider.failWrites = false
        files.ensure(id)
        assertEquals("", db.transcriptDao().get(id)!!.fileError)
        assertFalse(files.readDocument(id)!!.hasRecognition)
        assertNull(files.readTimed(id))
        assertEquals(original, legacy.readText())
    }
    @Test fun structuredTranscriptReadsThroughAnOpaqueDocumentId() {
        val doc=document()
        db.transcriptDao().update(db.transcriptDao().get(id)!!.copy(text=doc.text,
            sourceHash=doc.sourceHash, alignmentJson=doc.encode()))
        files.ensure(id)
        assertTrue(db.transcriptDao().get(id)!!.sidecarPath.endsWith("opaque-subtitle"))
        assertFalse(File(category,"speech.txt").exists())
        assertEquals(doc,TimedTranscript.decode(File(category,"speech.wav.golos").readText()))
        assertEquals("Привет",files.read(id))
        assertEquals(doc,files.readTimed(id))
    }
    @Test fun mimeSensitiveProviderDoesNotAppendJsonToTheGolosExtension() {
        provider.appendMimeExtension = true
        val doc = document()
        db.transcriptDao().update(db.transcriptDao().get(id)!!.copy(text = doc.text,
            sourceHash = doc.sourceHash, alignmentJson = doc.encode()))
        files.ensure(id)
        assertEquals(TimedTranscript.MIME_TYPE, provider.lastCreatedMime)
        assertTrue(File(category, "speech.wav.golos").exists())
        assertFalse(File(category, "speech.wav.golos.json").exists())
        assertEquals(doc, files.readTimed(id))
    }
    @Test fun structuredTranscriptDiscoveryRestoresTokensAndChecksAudioIdentity() {
        val doc=document()
        File(category,"speech.wav.golos").writeText(doc.encode())
        db.transcriptDao().delete(id)
        assertTrue(files.discover(id,"speech.wav",SafStorage(context).children(uri("root/category"))))
        assertEquals(doc,files.readTimed(id))
        assertEquals(1,db.transcriptDao().tokenRows(id).size)
        db.transcriptDao().delete(id)
        File(category,"speech.wav.golos").writeText(doc.copy(sourceHash="a".repeat(64)).encode())
        assertFalse(files.discover(id,"speech.wav",SafStorage(context).children(uri("root/category"))))
        assertNull(db.transcriptDao().get(id))
    }

    @Test fun writesUtf8BesideAudioInTheSelectedAndroidFolder() {
        files.ensure(id)
        assertEquals("Привет, мир!", File(category, "speech.txt").readText())
        assertFalse(File(temporary.root, "speech.txt").exists())
        assertEquals(uri("root/category/speech.txt"), db.transcriptDao().get(id)!!.sidecarPath)
        assertEquals("", db.transcriptDao().get(id)!!.fileError)
    }

    @Test fun discoveryLinksAnExistingTxtThroughTheAndroidProviderWithoutRenamingOrWritingIt() {
        db.transcriptDao().delete(id)
        val existing = File(category, "speech.TXT").apply { writeText("Текст до распознавания") }
        val children = SafStorage(context).children(uri("root/category"))
        assertTrue(files.discover(id, "speech.wav", children))
        assertEquals("Текст до распознавания", files.read(id))
        assertEquals(Transcript.DONE, db.transcriptDao().get(id)!!.state)
        assertEquals(Transcript.EXISTING_TEXT, db.transcriptDao().get(id)!!.engineId)
        files.ensure(id)
        assertEquals("Текст до распознавания", existing.readText())
        assertFalse(File(category, "speech.txt").exists())
        assertEquals(1, category.listFiles()!!.count { it.extension.equals("txt", ignoreCase = true) })
    }

    @Test fun theSameTxtThroughAnotherTreeGrantIsNotAnUnrelatedFile() {
        files.ensure(id)
        File(category, "speech.txt").writeText("Правка во внешнем редакторе")
        val entry = db.libraryDao().get(id)!!
        db.libraryDao().save(entry.copy(rootUri = nestedTree.toString(), folderUri = uri("root/category", nestedTree),
            documentUri = uri("root/category/speech.wav", nestedTree)))
        db.recordDao().updateLocation(id, uri("root/category/speech.wav", nestedTree))
        files.ensure(id)
        assertEquals(uri("root/category/speech.txt", nestedTree), db.transcriptDao().get(id)!!.sidecarPath)
        assertEquals("Правка во внешнем редакторе", files.read(id))
        assertEquals(1, category.listFiles()!!.count { it.extension == "txt" })
    }

    @Test fun finishingAPendingSaveDoesNotDeleteTheSameDocumentThroughItsOldUri() {
        files.ensure(id)
        val transcript = db.transcriptDao().get(id)!!
        db.transcriptDao().update(transcript.copy(sidecarPath = uri("root/category/speech.txt", nestedTree),
            previousSidecarPath = transcript.sidecarPath, fileError = "Pending"))
        files.ensure(id)
        assertTrue(File(category, "speech.txt").exists())
        assertEquals("Привет, мир!", File(category, "speech.txt").readText())
        assertEquals("", db.transcriptDao().get(id)!!.previousSidecarPath)
        assertEquals("", db.transcriptDao().get(id)!!.fileError)
    }

    @Test fun anUntrackedTxtCanBeReadButIsOnlyReplacedAfterConfirmingThatDocument() {
        val existing = File(category, "speech.txt").apply { writeText("Существующий текст") }
        val conflict = assertThrows(TranscriptFileConflict::class.java) { files.ensure(id) }
        files.failed(id, conflict)
        assertEquals("speech.txt", conflict.fileName)
        assertTrue(db.transcriptDao().get(id)!!.fileError.contains("speech.txt"))
        assertEquals("Существующий текст", SafStorage(context).input(conflict.path).bufferedReader().use { it.readText() })
        assertEquals("Существующий текст", existing.readText())
        assertEquals("Привет, мир!", files.read(id))
        assertEquals("", db.transcriptDao().get(id)!!.sidecarPath)
        files.ensure(id, replaceExisting = conflict.path)
        assertEquals("Привет, мир!", existing.readText())
        assertEquals(conflict.path, db.transcriptDao().get(id)!!.sidecarPath)
        assertEquals("", db.transcriptDao().get(id)!!.fileError)
        assertEquals(1, category.listFiles()!!.count { it.extension == "txt" })
    }

    @Test fun confirmingTheOldConflictDoesNotReplaceADifferentFileAfterAudioMoves() {
        val previous = File(category, "speech.txt").apply { writeText("Первый файл") }
        val conflict = assertThrows(TranscriptFileConflict::class.java) { files.ensure(id) }
        val other = temporary.newFolder("other")
        File(other, "speech.wav").writeBytes(byteArrayOf(1, 2, 3))
        val otherText = File(other, "speech.txt").apply { writeText("Другой файл") }
        db.recordDao().updateLocation(id, uri("root/other/speech.wav"))
        val entry = db.libraryDao().get(id)!!
        db.libraryDao().save(entry.copy(folderUri = uri("root/other"), documentUri = uri("root/other/speech.wav")))
        val next = assertThrows(TranscriptFileConflict::class.java) { files.ensure(id, replaceExisting = conflict.path) }
        assertNotEquals(conflict.path, next.path)
        assertThrows(TranscriptFileConflict::class.java) { files.keepExisting(id, conflict.path) }
        assertEquals("Первый файл", previous.readText())
        assertEquals("Другой файл", otherText.readText())
        assertEquals("", db.transcriptDao().get(id)!!.sidecarPath)
    }

    @Test fun keepingTheExistingTxtLinksItToAudioAndCarriesExternalEditsWhenAudioMoves() {
        val existing = File(category, "speech.txt").apply { writeText("Выбранный пользователем текст") }
        val conflict = assertThrows(TranscriptFileConflict::class.java) { files.ensure(id) }
        files.keepExisting(id, conflict.path)
        val linked = db.transcriptDao().get(id)!!
        assertEquals(conflict.path, linked.sidecarPath)
        assertEquals("Выбранный пользователем текст", linked.text)
        assertEquals(Transcript.EXISTING_TEXT, linked.engineId)
        assertEquals("Выбранный пользователем текст", existing.readText())
        assertEquals("Выбранный пользователем текст", files.read(id))
        existing.writeText("Позднее исправленный текст")
        val other = temporary.newFolder("other")
        assertTrue(File(category, "speech.wav").renameTo(File(other, "speech.wav")))
        db.recordDao().updateLocation(id, uri("root/other/speech.wav"))
        val entry = db.libraryDao().get(id)!!
        db.libraryDao().save(entry.copy(folderUri = uri("root/other"), documentUri = uri("root/other/speech.wav")))
        files.ensure(id)
        assertFalse(existing.exists())
        assertEquals("Позднее исправленный текст", File(other, "speech.txt").readText())
        assertEquals("Позднее исправленный текст", files.read(id))
    }

    @Test fun aMissingExistingTxtDoesNotDiscardTheRecognizedTextOrCreateANewFile() {
        val existing = File(category, "speech.txt").apply { writeText("Существующий текст") }
        val conflict = assertThrows(TranscriptFileConflict::class.java) { files.ensure(id) }
        assertTrue(existing.delete())
        assertThrows(FileNotFoundException::class.java) { files.keepExisting(id, conflict.path) }
        assertFalse(existing.exists())
        assertEquals("Привет, мир!", db.transcriptDao().get(id)!!.text)
        assertEquals("", db.transcriptDao().get(id)!!.sidecarPath)
    }

    @Test fun bookmarksWithoutRecognitionUseTheSharedJsonThroughOpaqueDocumentUris() {
        db.transcriptDao().delete(id)
        val mark = AudioBookmark("a", 420, "Комментарий")
        files.updateBookmarks(id, listOf(mark))
        val row = db.transcriptDao().get(id)!!
        assertEquals(Transcript.DOCUMENT, row.state)
        assertTrue(row.sidecarPath.endsWith("opaque-subtitle"))
        assertEquals(listOf(mark), TimedTranscript.decode(File(category, "speech.wav.golos").readText()).bookmarks)
        assertNull(files.readTimed(id))
        db.bookmarkDao().delete(id)
        files.reloadBookmarks(id)
        assertEquals(listOf(mark), db.bookmarkDao().get(id).map { it.bookmark() })
    }

    @Test fun aProviderFailureAfterTruncationCanRecoverTextTokensAndBookmarksFromTheCache() {
        val doc = document()
        db.transcriptDao().update(db.transcriptDao().get(id)!!.copy(text = doc.text,
            sourceHash = doc.sourceHash, alignmentJson = doc.metadataJson()))
        db.transcriptDao().insertTokens(doc.tokens.rows(id))
        files.ensure(id)
        val marks = listOf(AudioBookmark("a", 300, "не потерять"))
        provider.failWrites = true
        assertThrows(java.io.IOException::class.java) { files.updateBookmarks(id, marks) }
        assertTrue(db.transcriptDao().get(id)!!.fileError.isNotBlank())
        assertEquals(marks, db.bookmarkDao().get(id).map { it.bookmark() })
        provider.failWrites = false
        files.ensure(id)
        val restored = TimedTranscript.decode(File(category, "speech.wav.golos").readText())
        assertEquals(doc.tokens, restored.tokens)
        assertEquals(doc.text, restored.text)
        assertEquals(marks, restored.bookmarks)
        assertEquals("", db.transcriptDao().get(id)!!.fileError)
    }

    @Test fun aBatchReportsAppliedPendingAndRecoversOneCanonicalSafDocument() = kotlinx.coroutines.runBlocking {
        val prefs = io.mockk.mockk<com.dimowner.audiorecorder.v2.data.PrefsV2>(relaxed = true)
        io.mockk.every { prefs.recordedRecordId } returns -1
        val library = com.dimowner.audiorecorder.v2.library.LibraryRepository(context, db, prefs)
        val doc = document()
        db.transcriptDao().update(db.transcriptDao().get(id)!!.copy(text = doc.text, sourceHash = doc.sourceHash, alignmentJson = doc.metadataJson()))
        db.transcriptDao().insertTokens(doc.tokens.rows(id)); files.ensure(id)
        val marks = listOf(AudioBookmark("selected", 300, "before"), AudioBookmark("keep", 500, "other"))
        files.updateBookmarks(id, marks)
        provider.failWrites = true
        val result = library.applyBookmarkBatch(id, BookmarkBatch(marks.take(1), comments = mapOf("selected" to "after")))
        assertTrue(result.documentPending); assertEquals(1, result.changed)
        assertEquals(listOf("after", "other"), db.bookmarkDao().get(id).map { it.comment })
        assertTrue(db.transcriptDao().get(id)!!.fileError.isNotEmpty())
        provider.failWrites = false
        library.reloadBookmarks(id)
        val restored = TimedTranscript.decode(File(category, "speech.wav.golos").readText())
        assertEquals(doc.text, restored.text); assertEquals(doc.tokens, restored.tokens)
        assertEquals(listOf("after", "other"), restored.bookmarks.map { it.comment })
        assertEquals("", db.transcriptDao().get(id)!!.fileError)
    }

    @Test fun cancellationAfterCreatingTheOwnedSafDocumentRemovesOnlyThatEmptyTarget() {
        val before = db.transcriptDao().get(id)
        var checks = 0
        try {
            files.updateBookmarks(id, listOf(AudioBookmark("cancelled", 300)), beforeCommit = {
                if (++checks == 2) throw kotlinx.coroutines.CancellationException("stop after create")
            })
            fail()
        } catch (_: kotlinx.coroutines.CancellationException) { }
        assertFalse(File(category, "speech.wav.golos").exists())
        assertTrue(File(category, "speech.wav").exists())
        assertEquals(before, db.transcriptDao().get(id)); assertTrue(db.bookmarkDao().get(id).isEmpty())
        files.updateBookmarks(id, listOf(AudioBookmark("retry", 300)))
        assertEquals("retry", db.bookmarkDao().get(id).single().id)
    }

    class FilesProvider : DocumentsProvider() {
        lateinit var root: File
        var failWrites = false
        var appendMimeExtension = false
        var lastCreatedMime = ""
        private fun file(id: String) = when (id) {
            "root" -> root
            "opaque-subtitle" -> File(root,"category/speech.wav.golos")
            else -> File(root,id.removePrefix("root/"))
        }
        private fun id(file: File) = if (file.name.endsWith(".golos") || file.name.endsWith(".golos.json")) "opaque-subtitle"
            else if (file == root) "root" else "root/" + file.relativeTo(root).invariantSeparatorsPath
        override fun onCreate() = true
        override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
            val parent = file(parentDocumentId).canonicalPath
            val child = file(documentId).canonicalPath
            return child == parent || child.startsWith(parent + File.separator)
        }
        override fun queryRoots(projection: Array<out String>?) = MatrixCursor(projection ?: arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))
        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor = rows(listOf(file(documentId)), projection)
        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
            rows(file(parentDocumentId).listFiles()?.toList() ?: throw FileNotFoundException(parentDocumentId), projection)
        private fun rows(files: List<File>, projection: Array<out String>?): Cursor {
            val selected = projection ?: arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            return MatrixCursor(selected).apply { files.forEach { file ->
                if (!file.exists()) throw FileNotFoundException(file.path)
                addRow(selected.map { column -> when (column) {
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID -> id(file)
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME -> file.name
                    DocumentsContract.Document.COLUMN_MIME_TYPE -> when {
                        file.isDirectory -> DocumentsContract.Document.MIME_TYPE_DIR
                        file.extension == "txt" -> "text/plain"
                        else -> "audio/wav"
                    }
                    DocumentsContract.Document.COLUMN_SIZE -> file.length()
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED -> file.lastModified()
                    else -> null
                } })
            } }
        }
        override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
            lastCreatedMime = mimeType
            val name = if (appendMimeExtension && mimeType == "application/json" && !displayName.endsWith(".json")) "$displayName.json" else displayName
            val child = File(file(parentDocumentId), name)
            check(child.createNewFile())
            return id(child)
        }
        override fun deleteDocument(documentId: String) {
            check(file(documentId).delete())
        }
        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
            if (failWrites && mode.contains('w')) {
                file(documentId).writeText("{partial")
                throw FileNotFoundException("Provider failure after truncation")
            }
            return ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))
        }
    }
}
