package com.dimowner.audiorecorder.v2.library

import android.content.Context
import android.provider.DocumentsContract
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import io.mockk.*
import kotlinx.coroutines.runBlocking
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
    private lateinit var migration: LibraryMigrationStatus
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
        migration = mockk<LibraryMigrationStatus>()
        every { migration.complete() } returns true
        library = LibraryRepository(context, db, prefs, migration)
    }

    @After fun cleanup() { unmockkConstructor(SafStorage::class); db.close() }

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

    @Test fun selectingLibraryWaitsForLegacyDatabaseMigration() {
        every { migration.complete() } returns false
        assertThrows(LibraryMigrationPending::class.java) { runBlocking { library.selectRoot(tree) } }
        assertFalse(library.snapshot.value.externalMode)
        assertTrue(db.recordDao().getAllRecords().isEmpty())
    }

    @Test fun pendingLegacyMigrationPreventsIndexInsertsButRetainsExistingMetadata() = runBlocking {
        library.selectRoot(tree); library.refresh()
        val record = db.recordDao().getAllRecords().single()
        db.recordDao().updateRecord(record.copy(description = "Keep"))
        every { migration.complete() } returns false
        files[rootUri] = listOf(audio(), audio("$tree/document/new", "New.m4a"))
        library.refresh()
        assertEquals(1, db.recordDao().getAllRecords().size)
        assertEquals("Keep", db.recordDao().getRecordById(record.id)!!.description)
        assertTrue(library.snapshot.value.message.isNotEmpty())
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

}
