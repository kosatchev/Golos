package com.dimowner.audiorecorder.v2.editing

import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.library.*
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
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class SafEditingTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var context: Context
    private lateinit var provider: FilesProvider
    private val tree = "content://edit.documents/tree/root"
    private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(android.net.Uri.parse(tree), id).toString()
    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        provider = FilesProvider().apply { root = temporary.root }
        provider.attachInfo(context, ProviderInfo().apply {
            authority = "edit.documents"; exported = true; grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = "android.permission.MANAGE_DOCUMENTS"
        })
        ShadowContentResolver.registerProviderInternal("edit.documents", provider)
    }
    @After fun close() { db.close() }
    @Test fun renameRecoversChangedDocumentUrisAndTheirBookmarkSidecar() = kotlinx.coroutines.runBlocking {
        val category = temporary.newFolder("category")
        val source = File(category, "speech.wav")
        RandomAccessFile(source, "rw").use { output ->
            WaveFile.header(output, WaveFile.pcmFormat(8000, 1), 32000); output.write(ByteArray(32000))
        }
        val id = db.recordDao().insertRecord(RecordEntity(name = "Speech", path = uri("root/category/speech.wav"), duration = 2000,
            created = 1, added = 1, removed = Long.MAX_VALUE, format = "wav", size = source.length(), sampleRate = 8000,
            channelCount = 1, bitrate = 0, isBookmarked = true, isWaveformProcessed = false,
            isMovedToRecycle = false, amps = intArrayOf(), description = "Keep note"))
        db.libraryDao().save(LibraryEntry(id, tree, uri("root/category"), "category",
            documentUri = uri("root/category/speech.wav"), state = LibraryEntry.READY))
        val prefs = io.mockk.mockk<com.dimowner.audiorecorder.v2.data.PrefsV2>(relaxed = true)
        io.mockk.every { prefs.recordedRecordId } returns -1L
        val library = LibraryRepository(context, db, prefs)
        library.saveBookmark(id, com.dimowner.audiorecorder.v2.transcription.AudioBookmark("mark", 600, "Keep"))
        val destination = uri("root/category/Renamed.wav")
        db.openHelper.writableDatabase.execSQL("""CREATE TEMP TRIGGER reject_rename BEFORE UPDATE ON records
            WHEN NEW.path = '$destination' BEGIN SELECT RAISE(ABORT, 'Interrupted URI publication'); END""")
        assertTrue(library.renameRecord(id, "Renamed"))
        assertTrue(File(category, "Renamed.wav").exists())
        assertTrue(db.editDao().jobs().isNotEmpty())
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_rename")
        LibraryRepository(context, db, prefs).recoverEdits()
        val row = db.recordDao().getRecordById(id)!!
        assertEquals(destination, row.path)
        assertEquals(destination, db.libraryDao().get(id)!!.documentUri)
        assertEquals("Keep note", row.description); assertTrue(row.isBookmarked)
        val document = com.dimowner.audiorecorder.v2.transcription.TranscriptFiles(context, db).readDocument(id)!!
        assertEquals("Keep", document.bookmarks.single().comment)
        assertEquals(uri("root/category/Renamed.wav.golos"), db.transcriptDao().get(id)!!.sidecarPath)
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun keepsAMiddleSelectionInTheSameSafFolderAndRetainsItsOriginal() {
        val category = temporary.newFolder("category")
        val file = File(category, "speech.wav")
        RandomAccessFile(file, "rw").use { output ->
            WaveFile.header(output, WaveFile.pcmFormat(8000, 1), 32000)
            output.write(ByteArray(32000) { (it % 127).toByte() })
        }
        val original = file.readBytes()
        val id = db.recordDao().insertRecord(RecordEntity(name = "Speech", path = uri("root/category/speech.wav"), duration = 2000,
            created = 1, added = 1, removed = Long.MAX_VALUE, format = "wav", size = file.length(), sampleRate = 8000,
            channelCount = 1, bitrate = 128000, isBookmarked = false, isWaveformProcessed = false,
            isMovedToRecycle = false, amps = intArrayOf(), description = "Note"))
        db.libraryDao().save(LibraryEntry(id, tree, uri("root/category"), "category",
            documentUri = uri("root/category/speech.wav"), state = LibraryEntry.READY))
        val storage = SafStorage(context)
        val files = com.dimowner.audiorecorder.v2.transcription.TranscriptFiles(context, db)
        val doc = com.dimowner.audiorecorder.v2.transcription.TimedTranscript(text = "Речь", sourceHash = storage.digest(uri("root/category/speech.wav")),
            durationMs = 2000, engineId = "test", completedSamples = 32000,
            tokens = listOf(com.dimowner.audiorecorder.v2.transcription.SpeechToken(1, "▁Речь", 500, 700)),
            bookmarks = listOf(com.dimowner.audiorecorder.v2.transcription.AudioBookmark("mark", 1000)))
        db.transcriptDao().save(com.dimowner.audiorecorder.v2.transcription.Transcript(id, state = "done", text = doc.text,
            alignmentJson = doc.encode(), sourceHash = doc.sourceHash))
        db.bookmarkDao().replace(id, doc.bookmarks)
        files.ensure(id)
        val edits = LibraryEdits(context, db, storage)
        provider.failRenames = true
        assertEquals(listOf(id), edits.apply(id, 250, AudioEditAction.KEEP_RANGE, end = 1750) {})
        assertTrue(db.editDao().jobs().isNotEmpty())
        assertNotNull(files.readTimed(id))
        provider.failRenames = false
        edits.recover()
        val result = db.recordDao().getRecordById(id)!!
        assertEquals("speech.wav", storage.stat(result.path).name)
        assertEquals("speech.wav.golos", storage.stat(db.transcriptDao().get(id)!!.sidecarPath).name)
        assertEquals(250L, files.readTimed(id)!!.tokens.single().startMs)
        assertEquals(750L, files.readTimed(id)!!.bookmarks.single().timeMs)
        assertTrue(db.editDao().jobs().isEmpty())
        edits.recover()
        assertNotNull(files.readTimed(id))
        assertEquals(1500L, result.duration)
        assertTrue(result.path.startsWith("content://"))
        assertEquals("category", db.libraryDao().get(id)!!.folderPath)
        assertArrayEquals(original, storage.input(db.editDao().origin(id)!!.audio).use { it.readBytes() })
        edits.apply(id, 0, AudioEditAction.RESTORE) {}
        assertEquals(doc, files.readTimed(id))
        assertArrayEquals(original, storage.input(db.recordDao().getRecordById(id)!!.path).use { it.readBytes() })
        assertTrue(db.editDao().jobs().isEmpty())
    }
    @Test fun editsAndRestoresRealDocumentsWithinTheirOriginalCategory() {
        val category = temporary.newFolder("category")
        val file = File(category, "speech.wav")
        RandomAccessFile(file, "rw").use { output ->
            WaveFile.header(output, WaveFile.pcmFormat(8000, 1), 32000); output.write(ByteArray(32000) { (it % 127).toByte() })
        }
        val original = file.readBytes()
        val id = db.recordDao().insertRecord(RecordEntity(name = "Speech", path = uri("root/category/speech.wav"), duration = 2000,
            created = 1, added = 1, removed = Long.MAX_VALUE, format = "wav", size = file.length(), sampleRate = 8000,
            channelCount = 1, bitrate = 128000, isBookmarked = false, isWaveformProcessed = false,
            isMovedToRecycle = false, amps = intArrayOf(), description = "Note"))
        db.libraryDao().save(LibraryEntry(id, tree, uri("root/category"), "category", documentUri = uri("root/category/speech.wav"), state = LibraryEntry.READY))
        val edits = LibraryEdits(context, db, SafStorage(context))
        val ids = edits.apply(id, 800, AudioEditAction.SPLIT) {}
        assertFalse(file.exists()); assertEquals(2, ids.size)
        assertTrue("The original document was read too many times: ${provider.originalReads.get()}", provider.originalReads.get() <= 3)
        for (part in ids) {
            val record = db.recordDao().getRecordById(part)!!
            assertTrue(record.path.startsWith("content://"))
            assertEquals("category", db.libraryDao().get(part)!!.folderPath)
            assertTrue(SafStorage(context).input(record.path).use { it.read() } >= 0)
        }
        val origin = db.editDao().origin(id)!!
        assertArrayEquals(original, SafStorage(context).input(origin.audio).use { it.readBytes() })
        assertTrue(File(temporary.root, ORIGINALS_DIRECTORY).isDirectory)
        val restored = edits.apply(id, 0, AudioEditAction.RESTORE) {}.single()
        assertArrayEquals(original, SafStorage(context).input(db.recordDao().getRecordById(restored)!!.path).use { it.readBytes() })
        assertEquals("category", db.libraryDao().get(restored)!!.folderPath)
        edits.apply(ids[0], 400, AudioEditAction.DELETE_BEFORE) {}
        edits.apply(ids[1], 600, AudioEditAction.DELETE_AFTER) {}
        edits.apply(restored, 1000, AudioEditAction.DELETE_AFTER) {}
        listOf(ids[0], ids[1], restored).forEach { current ->
            assertEquals(origin.copy(recordId = current), db.editDao().origin(current))
        }
        assertEquals(1, File(temporary.root, ORIGINALS_DIRECTORY).listFiles()!!.size)
        assertArrayEquals(original, SafStorage(context).input(origin.audio).use { it.readBytes() })
        assertEquals(2, category.listFiles()!!.size)
        assertTrue(File(context.cacheDir, "audio-edits").listFiles().orEmpty().isEmpty())
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun namedSplitCreatesBothChosenDocumentsInTheSameAndroidFolder() {
        val category = temporary.newFolder("category")
        val source = File(category, "speech.wav")
        RandomAccessFile(source, "rw").use { output ->
            WaveFile.header(output, WaveFile.pcmFormat(8000, 1), 32000)
            output.write(ByteArray(32000) { (it % 127).toByte() })
        }
        val original = source.readBytes()
        val id = db.recordDao().insertRecord(RecordEntity(name = "Speech", path = uri("root/category/speech.wav"), duration = 2000,
            created = 1, added = 1, removed = Long.MAX_VALUE, format = "wav", size = source.length(), sampleRate = 8000,
            channelCount = 1, bitrate = 128000, isBookmarked = false, isWaveformProcessed = false,
            isMovedToRecycle = false, amps = intArrayOf()))
        db.libraryDao().save(LibraryEntry(id, tree, uri("root/category"), "category",
            documentUri = uri("root/category/speech.wav"), state = LibraryEntry.READY))
        val storage = SafStorage(context)
        val ids = LibraryEdits(context, db, storage).apply(id, 800, AudioEditAction.SPLIT,
            splitNames = listOf("Начало.wav", "Конец.wav")) {}
        assertEquals(setOf("Начало.wav", "Конец.wav"), category.listFiles()!!.map { it.name }.toSet())
        assertEquals(listOf("Начало", "Конец"), ids.map { db.recordDao().getRecordById(it)!!.name })
        assertEquals(listOf(800L, 1200L), ids.map { db.recordDao().getRecordById(it)!!.duration })
        assertArrayEquals(original, storage.input(db.editDao().origin(id)!!.audio).use { it.readBytes() })
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun aDraftCannotDeleteAnExternalDocumentReplacementWhenAnOlderOriginalExists() = kotlinx.coroutines.runBlocking {
        val category = temporary.newFolder("category")
        val file = File(category, "speech.wav")
        RandomAccessFile(file, "rw").use { output ->
            WaveFile.header(output, WaveFile.pcmFormat(8000, 1), 32000)
            output.write(ByteArray(32000) { (it % 127).toByte() })
        }
        val id = db.recordDao().insertRecord(RecordEntity(name = "Speech", path = uri("root/category/speech.wav"), duration = 2000,
            created = 1, added = 1, removed = Long.MAX_VALUE, format = "wav", size = file.length(), sampleRate = 8000,
            channelCount = 1, bitrate = 128000, isBookmarked = false, isWaveformProcessed = false,
            isMovedToRecycle = false, amps = intArrayOf()))
        db.libraryDao().save(LibraryEntry(id, tree, uri("root/category"), "category",
            documentUri = uri("root/category/speech.wav"), state = LibraryEntry.READY))
        val prefs = io.mockk.mockk<com.dimowner.audiorecorder.v2.data.PrefsV2>(relaxed = true)
        io.mockk.every { prefs.recordedRecordId } returns -1L
        val library = LibraryRepository(context, db, prefs)
        library.editRecord(id, 0, AudioEditAction.KEEP_RANGE, end = 1500)
        val (record, hash) = library.prepareEditorSource(id)!!
        val expected = AudioEditSource(id, hash, record.added, record.duration)
        val storage = SafStorage(context)
        val origin = db.editDao().origin(id)!!
        val archived = storage.input(origin.audio).use { it.readBytes() }
        RandomAccessFile(file, "rw").use { output ->
            output.seek(44); output.write(ByteArray((file.length() - 44).toInt()) { 42 })
        }
        val replacement = file.readBytes()
        try {
            library.editRecord(id, 0, AudioEditAction.KEEP_RANGE, end = 1000, expectedSource = expected)
            fail("The changed document must be preserved")
        } catch (failure: com.dimowner.audiorecorder.v2.data.RecordOperationRejected) {
            assertEquals(com.dimowner.audiorecorder.v2.data.RecordFailure.SOURCE_CHANGED, failure.reason)
        }
        assertArrayEquals(replacement, storage.input(record.path).use { it.readBytes() })
        assertArrayEquals(archived, storage.input(origin.audio).use { it.readBytes() })
        assertEquals(record.path, db.recordDao().getRecordById(id)!!.path)
        assertEquals(1500L, db.recordDao().getRecordById(id)!!.duration)
        assertTrue(db.editDao().jobs().isEmpty())
    }

    class FilesProvider : DocumentsProvider() {
        lateinit var root: File
        var failRenames = false
        val originalReads = java.util.concurrent.atomic.AtomicInteger()
        private val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        private fun file(id: String): File = if (id == "root") root else File(root, id.removePrefix("root/"))
        private fun id(file: File) = if (file == root) "root" else "root/" + file.relativeTo(root).invariantSeparatorsPath
        override fun onCreate() = true
        override fun isChildDocument(parentDocumentId: String, documentId: String) =
            documentId == parentDocumentId || documentId.startsWith(parentDocumentId + "/")
        override fun queryRoots(projection: Array<out String>?) = MatrixCursor(projection ?: arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))
        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor = rows(listOf(file(documentId)), projection)
        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
            rows(file(parentDocumentId).listFiles()?.toList() ?: throw FileNotFoundException(parentDocumentId), projection)
        private fun rows(files: List<File>, projection: Array<out String>?): Cursor {
            val selected = projection ?: columns
            return MatrixCursor(selected).apply { files.forEach { file ->
                if (!file.exists()) throw FileNotFoundException(file.path)
                addRow(selected.map { column -> when (column) {
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID -> id(file)
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME -> file.name
                    DocumentsContract.Document.COLUMN_MIME_TYPE -> if (file.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "audio/wav"
                    DocumentsContract.Document.COLUMN_SIZE -> file.length()
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED -> file.lastModified()
                    else -> null
                } })
            } }
        }
        override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
            val child = File(file(parentDocumentId), displayName)
            check(if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) child.mkdir() else child.createNewFile())
            return id(child)
        }
        override fun deleteDocument(documentId: String) {
            val target = file(documentId)
            if (!target.exists()) throw FileNotFoundException(documentId)
            check(target.deleteRecursively())
        }
        override fun renameDocument(documentId: String, displayName: String): String {
            if (failRenames) throw java.io.IOException("Provider rename failure")
            val old = file(documentId)
            val target = File(old.parentFile, displayName)
            check(!target.exists() && old.renameTo(target))
            return id(target)
        }
        override fun openDocument(documentId: String, mode: String, signal: android.os.CancellationSignal?): ParcelFileDescriptor {
            if (documentId == "root/category/speech.wav" && mode == "r") originalReads.incrementAndGet()
            return ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))
        }
    }
}
