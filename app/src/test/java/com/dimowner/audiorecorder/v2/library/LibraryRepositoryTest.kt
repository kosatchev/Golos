package com.dimowner.audiorecorder.v2.library

import android.content.Context
import android.provider.DocumentsContract
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.transcription.Transcript
import io.mockk.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class LibraryRepositoryTest {
    private val tree = "content://test.documents/tree/root"
    private val rootUri = "$tree/document/root"
    private val fileUri = "$tree/document/audio"
    private val childUri = "$tree/document/lectures"
    private val files = mutableMapOf<String, List<LibraryDocument>>()
    private lateinit var db: AppDatabase
    private lateinit var library: LibraryRepository

    private lateinit var context: Context
    private fun audio(uri: String = fileUri, name: String = "Meeting.m4a") = LibraryDocument(uri, name, "audio/mp4", 100, 10)

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("recording_library", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        mockkConstructor(SafStorage::class)
        every { anyConstructed<SafStorage>().rootDocument(any()) } answers { firstArg<String>() + "/document/root" }
        every { anyConstructed<SafStorage>().children(any()) } answers {
            files[firstArg<String>()] ?: throw IOException("Unavailable folder")
        }
        every { anyConstructed<SafStorage>().metadata(any()) } returns AudioMetadata(1000, 16000, 1, 128000)
        every { anyConstructed<SafStorage>().digest(any(), any()) } returns "same-content"
        every { anyConstructed<SafStorage>().stat(any()) } answers {
            val uri = firstArg<String>()
            files.values.flatten().first { it.uri == uri }
        }
        files[rootUri] = listOf(audio())
        val prefs = mockk<PrefsV2>(relaxed = true)
        every { prefs.recordedRecordId } returns -1


        library = LibraryRepository(context, db, prefs)
    }

    @After fun cleanup() { unmockkConstructor(SafStorage::class); db.close() }

    private fun importedFile() = java.io.File(context.filesDir, "import-test.wav").apply { writeText("Audio bytes") }

    @Test fun privateImportDoesNotCreateAnExternalDirectory() = runBlocking {
        val source = importedFile()
        try {
            val id = library.importAudio(source, AudioMetadata(1000, 16000, 1, 0), LibrarySnapshot())
            assertEquals(source.path, db.recordDao().getRecordById(id)!!.path)
            assertNull(db.libraryDao().get(id))
            assertTrue(source.exists())
            verify(exactly = 0) { anyConstructed<SafStorage>().create(any(), any(), any()) }
        } finally { source.delete() }
    }

    @Test fun unavailableSharedRootRetainsCopyAndDurableImportDestination() = runBlocking {
        val source = importedFile()
        files.remove(rootUri)
        try {
            val id = library.importAudio(source, AudioMetadata(1000, 16000, 1, 0), LibrarySnapshot(externalMode = true, rootUri = tree))
            val entry = db.libraryDao().get(id)!!
            assertEquals(LibraryEntry.WAITING, entry.state)
            assertEquals(LibraryRepository.IMPORT_DIRECTORY, entry.folderPath)
            assertEquals(tree, entry.rootUri)
            assertTrue(entry.error.isNotEmpty())
            assertEquals(source.path, db.recordDao().getRecordById(id)!!.path)
            assertTrue(source.exists())
        } finally { source.delete() }
    }

    @Test fun sharedImportCreatesFolderAndOnlyDeletesVerifiedLocalCopy() = runBlocking {
        val source = importedFile()
        val folder = "$tree/document/import"
        val target = "$tree/document/imported-audio"
        files[rootUri] = emptyList()
        files[folder] = emptyList()
        every { anyConstructed<SafStorage>().create(rootUri, DocumentsContract.Document.MIME_TYPE_DIR, LibraryRepository.IMPORT_DIRECTORY) } returns folder
        every { anyConstructed<SafStorage>().create(folder, any(), any()) } returns target
        every { anyConstructed<SafStorage>().copy(source.path, target, any()) } just Runs
        try {
            val id = library.importAudio(source, AudioMetadata(1000, 16000, 1, 0), LibrarySnapshot(externalMode = true, rootUri = tree))
            assertEquals(target, db.recordDao().getRecordById(id)!!.path)
            assertEquals(LibraryEntry.READY, db.libraryDao().get(id)!!.state)
            assertEquals("", db.libraryDao().get(id)!!.sourcePath)
            assertFalse(source.exists())
        } finally { source.delete() }
    }

    @Test fun deferredImportResumesAfterSharedRootBecomesAvailable() = runBlocking {
        val source = importedFile()
        val folder = "$tree/document/import"
        val target = "$tree/document/imported-audio"
        files.remove(rootUri)
        try {
            val id = library.importAudio(source, AudioMetadata(1000, 16000, 1, 0), LibrarySnapshot(externalMode = true, rootUri = tree))
            assertTrue(source.exists())
            files[rootUri] = listOf(LibraryDocument(folder, LibraryRepository.IMPORT_DIRECTORY, DocumentsContract.Document.MIME_TYPE_DIR, 0, 0))
            files[folder] = listOf(audio(target, db.libraryDao().get(id)!!.targetName))
            every { anyConstructed<SafStorage>().copy(source.path, target, any()) } just Runs
            library.refresh()
            assertEquals(LibraryEntry.READY, db.libraryDao().get(id)!!.state)
            assertEquals(target, db.recordDao().getRecordById(id)!!.path)
            assertEquals("", db.libraryDao().get(id)!!.error)
            assertFalse(source.exists())
        } finally { source.delete() }
    }

    @Test fun sharedImportReusesExistingImportFolder() = runBlocking {
        val source = importedFile()
        val folder = "$tree/document/import"
        files[rootUri] = listOf(LibraryDocument(folder, LibraryRepository.IMPORT_DIRECTORY, DocumentsContract.Document.MIME_TYPE_DIR, 0, 0))
        files[folder] = emptyList()
        every { anyConstructed<SafStorage>().create(folder, any(), any()) } throws IOException("Read only")
        try {
            val id = library.importAudio(source, AudioMetadata(1000, 16000, 1, 0), LibrarySnapshot(externalMode = true, rootUri = tree))
            assertEquals(folder, db.libraryDao().get(id)!!.folderUri)
            assertTrue(source.exists())
            verify(exactly = 0) { anyConstructed<SafStorage>().create(rootUri, any(), any()) }
        } finally { source.delete() }
    }

    @Test fun importReservesANewDocumentInsteadOfOverwritingAnUnownedBasename() = runBlocking {
        val source = importedFile()
        val folder = "$tree/document/import"
        val userFile = "$tree/document/user-audio"
        val destination = "$tree/document/new-import"
        files[rootUri] = listOf(LibraryDocument(folder, LibraryRepository.IMPORT_DIRECTORY, DocumentsContract.Document.MIME_TYPE_DIR, 0, 0))
        files[folder] = listOf(audio(userFile, source.name))
        var copied = false
        every { anyConstructed<SafStorage>().digest(userFile, any()) } returns "user-content"
        every { anyConstructed<SafStorage>().digest(destination, any()) } answers {
            if (!copied) throw java.io.FileNotFoundException(destination)
            "same-content"
        }
        every { anyConstructed<SafStorage>().create(folder, any(), match { TransferNames.reserved(it) }) } returns destination
        every { anyConstructed<SafStorage>().copy(source.path, destination, any()) } answers { copied = true }
        try {
            val id = library.importAudio(source, AudioMetadata(1000, 16000, 1, 0), LibrarySnapshot(externalMode = true, rootUri = tree))
            assertEquals(destination, db.recordDao().getRecordById(id)!!.path)
            assertTrue(copied)
            verify(exactly = 0) { anyConstructed<SafStorage>().copy(any(), userFile, any()) }
            verify(exactly = 0) { anyConstructed<SafStorage>().delete(userFile) }
        } finally { source.delete() }
    }

    @Test fun deletingALegacyPendingImportDoesNotAdoptOrDeleteAMatchingUserFile() = runBlocking {
        val source = importedFile()
        val folder = "$tree/document/import"
        val userFile = "$tree/document/user-audio"
        files[folder] = listOf(audio(userFile, source.name))
        val id = library.importAudio(source, AudioMetadata(1000, 16000, 1, 0), LibrarySnapshot())
        db.libraryDao().save(LibraryEntry(id, tree, folder, LibraryRepository.IMPORT_DIRECTORY,
            sourcePath = source.path, targetName = source.name, documentUri = userFile, state = LibraryEntry.COPYING))
        assertTrue(library.deleteRecord(id))
        verify(exactly = 0) { anyConstructed<SafStorage>().delete(userFile) }
        assertNull(db.recordDao().getRecordById(id))
    }

    @Test fun legacyCopyingIntentWithAnUnprovenUriReservesAFreshDestination() = runBlocking {
        val source = importedFile()
        val folder = "$tree/document/import"
        val userFile = "$tree/document/user-audio"
        val destination = "$tree/document/new-import"
        files[rootUri] = listOf(LibraryDocument(folder, LibraryRepository.IMPORT_DIRECTORY, DocumentsContract.Document.MIME_TYPE_DIR, 0, 0))
        files[folder] = listOf(audio(userFile, source.name))
        var copied = false
        every { anyConstructed<SafStorage>().digest(userFile, any()) } returns "user-content"
        every { anyConstructed<SafStorage>().digest(destination, any()) } answers {
            if (!copied) throw java.io.FileNotFoundException(destination)
            "same-content"
        }
        every { anyConstructed<SafStorage>().create(folder, any(), match { TransferNames.reserved(it) }) } answers {
            files[folder] = files.getValue(folder) + audio(destination, thirdArg())
            destination
        }
        every { anyConstructed<SafStorage>().copy(source.path, destination, any()) } answers { copied = true }
        try {
            val id = library.importAudio(source, AudioMetadata(1000, 16000, 1, 0), LibrarySnapshot())
            db.libraryDao().save(LibraryEntry(id, tree, folder, LibraryRepository.IMPORT_DIRECTORY,
                sourcePath = source.path, targetName = source.name, documentUri = userFile, state = LibraryEntry.COPYING))
            library.refresh()
            assertEquals(destination, db.recordDao().getRecordById(id)!!.path)
            assertTrue(copied)
            assertTrue(TransferNames.reserved(db.libraryDao().get(id)!!.targetName))
            verify(exactly = 0) { anyConstructed<SafStorage>().copy(any(), userFile, any()) }
            verify(exactly = 0) { anyConstructed<SafStorage>().delete(userFile) }
        } finally { source.delete() }
    }

    @Test fun directoryScanLinksExistingTxtBeforeRecognitionWithoutWritingIt() = runBlocking {
        val txt = LibraryDocument("$tree/document/text", "Meeting.txt", "text/plain", 50, 10)
        files[rootUri] = listOf(audio(), txt)
        every { anyConstructed<SafStorage>().input(txt.uri) } answers { "Готовая расшифровка".byteInputStream() }
        library.selectRoot(tree); library.refresh(); library.refresh()
        val record = db.recordDao().getAllRecords().single()
        val transcript = db.transcriptDao().get(record.id)!!
        assertEquals(Transcript.DONE, transcript.state)
        assertEquals(Transcript.EXISTING_TEXT, transcript.engineId)
        assertEquals("Готовая расшифровка", transcript.text)
        assertEquals(txt.uri, transcript.sidecarPath)
        assertEquals("", transcript.fileError)
        verify(exactly = 1) { anyConstructed<SafStorage>().input(txt.uri) }
        verify(exactly = 0) { anyConstructed<SafStorage>().create(any(), any(), any()) }
        verify(exactly = 0) { anyConstructed<SafStorage>().copy(any(), any(), any()) }
    }

    @Test fun aTxtAddedLaterLinksWithoutDecodingAnUnchangedAudioAgain() = runBlocking {
        library.selectRoot(tree); library.refresh()
        val record = db.recordDao().getAllRecords().single()
        assertNull(db.transcriptDao().get(record.id))
        val txt = LibraryDocument("$tree/document/text", "Meeting.TXT", "text/plain", 50, 10)
        files[rootUri] = listOf(audio(), txt)
        every { anyConstructed<SafStorage>().input(txt.uri) } answers { "Добавленный TXT".byteInputStream() }
        library.refresh()
        assertEquals(txt.uri, db.transcriptDao().get(record.id)!!.sidecarPath)
        assertEquals("Добавленный TXT", library.readTranscript(record.id))
        assertEquals("", db.transcriptDao().get(record.id)!!.fileError)
        verify(exactly = 1) { anyConstructed<SafStorage>().metadata(any()) }
        verify(exactly = 0) { anyConstructed<SafStorage>().create(any(), any(), any()) }
    }

    @Test fun discoveryKeepsAnExistingAppTranscriptInsteadOfSilentlyChoosingAnotherVersion() = runBlocking {
        library.selectRoot(tree); library.refresh()
        val record = db.recordDao().getAllRecords().single()
        db.transcriptDao().save(Transcript(record.id, state = Transcript.DONE, text = "Текст приложения"))
        val txt = LibraryDocument("$tree/document/text", "Meeting.txt", "text/plain", 50, 10)
        files[rootUri] = listOf(audio(), txt)
        library.refresh()
        val transcript = db.transcriptDao().get(record.id)!!
        assertEquals("Текст приложения", transcript.text)
        assertEquals("", transcript.sidecarPath)
        assertTrue(transcript.fileError.contains("Meeting.txt"))
        verify(exactly = 0) { anyConstructed<SafStorage>().input(txt.uri) }
    }

    @Test fun aSameNameTxtFromAnotherFolderIsNotLinked() = runBlocking {
        val txt = LibraryDocument("$tree/document/text", "Meeting.txt", "text/plain", 50, 10)
        files[rootUri] = listOf(audio(), LibraryDocument(childUri, "Lectures", DocumentsContract.Document.MIME_TYPE_DIR, 0, 10))
        files[childUri] = listOf(txt)
        library.selectRoot(tree); library.refresh()
        assertNull(db.transcriptDao().get(db.recordDao().getAllRecords().single().id))
        verify(exactly = 0) { anyConstructed<SafStorage>().input(txt.uri) }
    }

    @Test fun twoAudioFormatsWithTheSameNameAreNotBothAssignedOneTxt() = runBlocking {
        val txt = LibraryDocument("$tree/document/text", "Meeting.txt", "text/plain", 50, 10)
        files[rootUri] = listOf(audio(), audio("$tree/document/second", "Meeting.wav"), txt)
        library.selectRoot(tree); library.refresh()
        val records = db.recordDao().getAllRecords()
        assertEquals(2, records.size)
        records.forEach { assertNull(db.transcriptDao().get(it.id)) }
        verify(exactly = 0) { anyConstructed<SafStorage>().input(txt.uri) }
    }

    @Test fun speechSnapshotDoesNotWaitForAnUnrelatedDirectoryScan() = runBlocking {
        library.selectRoot(tree); library.refresh()
        val source = java.io.File(context.cacheDir, "speech-source.wav").apply { writeText("Stable audio snapshot") }
        val target = java.io.File(context.cacheDir, "speech-copy.wav")
        val row = db.recordDao().getAllRecords().single().copy(id = 0, path = source.path)
        val id = db.recordDao().insertRecord(row)
        every { anyConstructed<SafStorage>().input(source.path) } answers { source.inputStream() }
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        every { anyConstructed<SafStorage>().children(rootUri) } answers {
            entered.countDown()
            check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
            files.getValue(rootUri)
        }
        val scan = async(Dispatchers.IO) { library.refresh() }
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, java.util.concurrent.TimeUnit.SECONDS) })
            val prepared = withTimeout(2000) { withContext(Dispatchers.IO) { library.prepareTranscription(id, target) {} } }
            assertEquals(id, prepared.first.id)
            assertEquals(source.readText(), target.readText())
        } finally { release.countDown(); scan.await(); source.delete(); target.delete() }
    }

    @Test fun originalArchiveIsExcludedFromTheRecordingTree() = runBlocking {
        val hidden = "$tree/document/originals"
        files[rootUri] = listOf(audio(), LibraryDocument(hidden, com.dimowner.audiorecorder.v2.editing.ORIGINALS_DIRECTORY,
            DocumentsContract.Document.MIME_TYPE_DIR, 0, 1))
        files[hidden] = listOf(audio("$tree/document/original-audio", "original.wav"))
        library.selectRoot(tree); library.refresh()
        assertEquals(1, db.recordDao().getAllRecords().size)
        assertFalse(library.snapshot.value.folders.any { it.uri == hidden })
        verify(exactly = 0) { anyConstructed<SafStorage>().children(hidden) }
    }

    @Test fun manuallyAddedAudioIsIndexedInPlaceAndRefreshDoesNotDuplicateIt() = runBlocking {
        library.selectRoot(tree)
        library.refresh()
        library.refresh()
        val record = db.recordDao().getAllRecords().single()
        assertEquals(fileUri, record.path)
        assertEquals("Meeting", record.name)
        assertEquals(1000L, record.duration)
        assertEquals(LibraryEntry.READY, db.libraryDao().get(record.id)!!.state)
        verify(exactly = 0) { anyConstructed<SafStorage>().copy(any(), any(), any()) }
    }

    @Test fun unavailableRootRetainsRecordNotesAndBookmark() = runBlocking {
        library.selectRoot(tree); library.refresh()
        val record = db.recordDao().getAllRecords().single()
        db.recordDao().updateRecord(record.copy(description = "Keep note", isBookmarked = true))
        files.remove(rootUri)
        library.refresh()
        val retained = db.recordDao().getRecordById(record.id)!!
        assertEquals("Keep note", retained.description)
        assertTrue(retained.isBookmarked)
        assertFalse(db.libraryDao().get(record.id)!!.available)
        assertTrue(library.snapshot.value.message.isNotEmpty())
        files[rootUri] = listOf(audio())
        library.refresh()
        assertTrue(db.libraryDao().get(record.id)!!.available)
        assertEquals("Keep note", db.recordDao().getRecordById(record.id)!!.description)
    }

    @Test fun externalMovePreservesRecordIdAndUserMetadata() = runBlocking {
        library.selectRoot(tree); library.refresh()
        val record = db.recordDao().getAllRecords().single()
        db.recordDao().updateRecord(record.copy(description = "Note", isBookmarked = true))
        files[rootUri] = listOf(LibraryDocument(childUri, "Lectures", DocumentsContract.Document.MIME_TYPE_DIR, 0, 10))
        val moved = "$tree/document/moved-audio"
        files[childUri] = listOf(audio(moved))
        library.refresh()
        val result = db.recordDao().getAllRecords().single()
        assertEquals(record.id, result.id)
        assertEquals("Note", result.description)
        assertTrue(result.isBookmarked)
        assertEquals(moved, result.path)
        assertEquals("Lectures", db.libraryDao().get(result.id)!!.folderPath)
    }

    @Test fun identicalCopiesAreNotArbitrarilyAssignedOldNotes() = runBlocking {
        library.selectRoot(tree); library.refresh()
        val record = db.recordDao().getAllRecords().single()
        db.recordDao().updateRecord(record.copy(description = "Original note"))
        files[rootUri] = listOf(audio("$tree/document/copy-a", "Copy A.m4a"), audio("$tree/document/copy-b", "Copy B.m4a"))
        library.refresh()
        assertEquals(3, db.recordDao().getAllRecords().size)
        assertFalse(db.libraryDao().get(record.id)!!.available)
        assertEquals("Original note", db.recordDao().getRecordById(record.id)!!.description)
        assertTrue(db.recordDao().getAllRecords().filter { it.id != record.id }.all { it.description.isEmpty() })
    }

    @Test fun externalRenameWithStableDocumentIdUpdatesNameAndPreservesNotes() = runBlocking {
        library.selectRoot(tree); library.refresh()
        val record = db.recordDao().getAllRecords().single()
        db.recordDao().updateRecord(record.copy(description = "Keep"))
        files[rootUri] = listOf(audio(name = "Renamed.m4a"))
        library.refresh()
        assertEquals("Renamed", db.recordDao().getRecordById(record.id)!!.name)
        assertEquals("Keep", db.recordDao().getRecordById(record.id)!!.description)
    }

    @Test fun changingStorageModeDoesNotRedirectPreparedRecording() = runBlocking {
        library.selectRoot(tree); library.refresh()
        val existing = db.recordDao().getAllRecords().single()
        val id = db.recordDao().insertRecord(existing.copy(id = 0, duration = 0, path = "/private/new.m4a"))
        library.prepareRecording(id, "/private/new.m4a")
        library.setExternalMode(false)
        library.selectFolder("")
        val prepared = db.libraryDao().get(id)!!
        assertEquals(rootUri, prepared.folderUri)
        assertEquals(tree, prepared.rootUri)
        assertEquals("/private/new.m4a", prepared.sourcePath)
        assertEquals(LibraryEntry.WAITING, prepared.state)
    }

    @Test fun overlappingTreeGrantsDoNotDuplicateTheSameDocument() = runBlocking {
        library.selectRoot(tree); library.refresh()
        val record = db.recordDao().getAllRecords().single()
        db.recordDao().updateRecord(record.copy(description = "Keep"))
        val secondTree = "content://test.documents/tree/second"
        val secondRoot = "$secondTree/document/root"
        files[secondRoot] = listOf(audio("$secondTree/document/audio"))
        library.selectRoot(secondTree); library.refresh()
        val result = db.recordDao().getAllRecords().single()
        assertEquals(record.id, result.id)
        assertEquals("Keep", result.description)
    }




    @Test fun unchangedContentPreservesWaveformWhenStoredSizeWasStale() = runBlocking {
        library.selectRoot(tree); library.refresh()
        val record = db.recordDao().getAllRecords().single()
        db.recordDao().updateRecord(record.copy(size = 99, amps = intArrayOf(2, 7, 3), isWaveformProcessed = true))
        library.refresh()
        val updated = db.recordDao().getRecordById(record.id)!!
        org.junit.Assert.assertArrayEquals(intArrayOf(2, 7, 3), updated.amps)
        org.junit.Assert.assertTrue(updated.isWaveformProcessed)
        org.junit.Assert.assertEquals(100L, updated.size)
    }

    private suspend fun selectEmptyCategory() {
        files[rootUri] = listOf(audio(), LibraryDocument(childUri, "Lectures", DocumentsContract.Document.MIME_TYPE_DIR, 0, 10))
        files[childUri] = emptyList()
        library.selectRoot(tree)
        library.refresh()
        library.selectFolder(childUri)
    }

    @Test fun deletingEmptySelectedCategoryReturnsToItsParentAndPersistsRecordingTarget() = runBlocking {
        selectEmptyCategory()
        every { anyConstructed<SafStorage>().delete(childUri) } answers {
            files.remove(childUri)
            files[rootUri] = files.getValue(rootUri).filterNot { it.uri == childUri }
            true
        }
        library.deleteEmptyFolder(childUri)
        assertEquals(rootUri, library.selectedFolder.value)
        assertEquals(rootUri, library.snapshot.value.recordingFolder)
        assertFalse(library.snapshot.value.folders.any { it.uri == childUri })
        assertEquals(rootUri, context.getSharedPreferences("recording_library", Context.MODE_PRIVATE).getString("folder", ""))
        verify(exactly = 1) { anyConstructed<SafStorage>().delete(childUri) }
    }

    @Test fun unsupportedOrZeroByteFilesAndSubdirectoriesPreventFolderDeletion() = runBlocking {
        selectEmptyCategory()
        val children = listOf(
            LibraryDocument("$tree/document/hidden", ".keep", "application/octet-stream", 0, 0),
            LibraryDocument("$tree/document/nested", "Nested", DocumentsContract.Document.MIME_TYPE_DIR, 0, 0),
        )
        for (child in children) {
            // Added outside the app after the last scan: deletion must query the provider.
            files[childUri] = listOf(child)
            assertThrows(LibraryFolderNotEmpty::class.java) { runBlocking { library.deleteEmptyFolder(childUri) } }
        }
        verify(exactly = 0) { anyConstructed<SafStorage>().delete(any()) }
        assertEquals(childUri, library.snapshot.value.recordingFolder)
    }

    @Test fun emptyCategoryWithPendingRecordingCannotBeDeleted() = runBlocking {
        selectEmptyCategory()
        val record = db.recordDao().getAllRecords().single()
        val id = db.recordDao().insertRecord(record.copy(id = 0, duration = 0, path = "/private/pending.m4a"))
        library.prepareRecording(id, "/private/pending.m4a")
        assertThrows(LibraryFolderInUse::class.java) { runBlocking { library.deleteEmptyFolder(childUri) } }
        verify(exactly = 0) { anyConstructed<SafStorage>().delete(any()) }
        assertEquals(childUri, db.libraryDao().get(id)!!.folderUri)
    }

    @Test fun libraryRootCannotBeDeletedEvenWhenEmpty() = runBlocking {
        files[rootUri] = emptyList()
        library.selectRoot(tree)
        library.refresh()
        assertThrows(IllegalArgumentException::class.java) { runBlocking { library.deleteEmptyFolder(rootUri) } }
        verify(exactly = 0) { anyConstructed<SafStorage>().delete(any()) }
    }

    @Test fun failedProviderDeletionKeepsSelectedFolderAndRecordingDestination() = runBlocking {
        selectEmptyCategory()
        every { anyConstructed<SafStorage>().delete(childUri) } returns false
        assertThrows(IllegalStateException::class.java) { runBlocking { library.deleteEmptyFolder(childUri) } }
        assertEquals(childUri, library.selectedFolder.value)
        assertEquals(childUri, library.snapshot.value.recordingFolder)
        assertTrue(library.snapshot.value.folders.any { it.uri == childUri })
        assertEquals(childUri, context.getSharedPreferences("recording_library", Context.MODE_PRIVATE).getString("folder", ""))
    }

    @Test fun choosingRecordingCategoryDoesNotFilterTheRecordingTree() = runBlocking {
        selectEmptyCategory()
        library.selectFolder(null)
        library.setExternalMode(false)
        library.useRecordingFolder(childUri)
        assertNull(library.selectedFolder.value)
        assertTrue(library.snapshot.value.externalMode)
        assertEquals(childUri, library.snapshot.value.recordingFolder)
    }

    @Test fun batchMoveReservesEverySelectedSourceWithoutCopyingOrDuplicatingIds() = runBlocking {
        selectEmptyCategory()
        val external = db.recordDao().getAllRecords().single()
        val localId = db.recordDao().insertRecord(external.copy(id = 0, name = "Local", path = "/private/local.m4a"))
        library.moveRecords(listOf(external.id, localId, external.id), childUri)
        val entries = db.libraryDao().all()
        assertEquals(2, entries.size)
        assertTrue(entries.all { it.folderUri == childUri && it.state == LibraryEntry.WAITING })
        assertEquals(external.path, db.libraryDao().get(external.id)!!.sourcePath)
        assertEquals("/private/local.m4a", db.libraryDao().get(localId)!!.sourcePath)
        assertEquals(external.path, db.recordDao().getRecordById(external.id)!!.path)
        verify(exactly = 0) { anyConstructed<SafStorage>().copy(any(), any(), any()) }
    }

    @Test fun invalidRecordPreventsTheEntireBatchFromBeingReserved() = runBlocking {
        selectEmptyCategory()
        val external = db.recordDao().getAllRecords().single()
        val original = db.libraryDao().get(external.id)
        val invalid = db.recordDao().insertRecord(external.copy(id = 0, duration = 0, path = "/private/unfinished.m4a"))
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { library.moveRecords(listOf(external.id, invalid), childUri) }
        }
        assertEquals(original, db.libraryDao().get(external.id))
        assertNull(db.libraryDao().get(invalid))
    }

    @Test fun inProgressTransferIsNotOverwrittenByAnotherBatchMove() = runBlocking {
        selectEmptyCategory()
        val external = db.recordDao().getAllRecords().single()
        val original = db.libraryDao().get(external.id)
        val busyId = db.recordDao().insertRecord(external.copy(id = 0, path = "/private/busy.m4a"))
        val pending = LibraryEntry(busyId, tree, rootUri, "", sourcePath = "/private/busy.m4a",
            documentUri = "$tree/document/partial", state = LibraryEntry.COPYING)
        db.libraryDao().save(pending)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { library.moveRecords(listOf(external.id, busyId), childUri) }
        }
        assertEquals(original, db.libraryDao().get(external.id))
        assertEquals(pending, db.libraryDao().get(busyId))
    }

    @Test fun batchMoveLeavesRecordAlreadyInDestinationUnchanged() = runBlocking {
        selectEmptyCategory()
        val external = db.recordDao().getAllRecords().single()
        val original = db.libraryDao().get(external.id)
        val localId = db.recordDao().insertRecord(external.copy(id = 0, path = "/private/local.m4a"))
        library.moveRecords(listOf(external.id, localId), rootUri)
        assertEquals(original, db.libraryDao().get(external.id))
        assertEquals(rootUri, db.libraryDao().get(localId)!!.folderUri)
        assertEquals(LibraryEntry.WAITING, db.libraryDao().get(localId)!!.state)
    }

}
