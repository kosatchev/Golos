package com.dimowner.audiorecorder.v2.editing

import android.app.Application
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.library.SafStorage
import com.dimowner.audiorecorder.v2.library.LibraryDocument
import com.google.gson.Gson
import io.mockk.*
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class EditJournalCompatibilityTest {
    @get:Rule val directory = TemporaryFolder()
    private fun fixture(name: String, values: Map<String, String>): String {
        var text = javaClass.getResourceAsStream("/edit-journals/$name.json")!!.bufferedReader().use { it.readText() }
        values.forEach { (key, value) -> text = text.replace("\"@$key@\"", Gson().toJson(value)) }
        return text
    }
    private fun withStore(test: (AppDatabase, LibraryEdits, SafStorage) -> Unit) {
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Application>()) {
            override fun getCacheDir() = File(directory.root, "cache").apply { mkdirs() }
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val storage = SafStorage(context)
        try { test(db, LibraryEdits(context, db, storage), storage) } finally { db.close() }
    }
    @Test fun oldRollbackPayloadWithoutOptionalFieldsRemovesOnlyItsReservation() = withStore { db, edits, _ ->
        val source = directory.newFile("source.wav").apply { writeText("original") }
        val staging = directory.newFile("staging.wav")
        db.editDao().save(EditJob("baseline-rollback", fixture("pre-refactor-rollback",
            mapOf("parent" to directory.root.path, "staging" to staging.path))))
        edits.recover(); edits.recover()
        assertFalse(staging.exists())
        assertEquals("original", source.readText())
        assertTrue(db.editDao().jobs().isEmpty())
    }
    @Test fun oldCommittedPayloadFinishesRetirementIdempotently() = withStore { db, edits, storage ->
        val source = directory.newFile("source.wav").apply { writeText("replaced") }
        val untouched = directory.newFile("untouched.wav").apply { writeText("keep") }
        db.editDao().save(EditJob("baseline-committed", fixture("pre-refactor-committed",
            mapOf("source" to source.path, "hash" to storage.digest(source.path)))))
        edits.recover(); edits.recover()
        assertFalse(source.exists())
        assertEquals("keep", untouched.readText())
        assertTrue(db.editDao().jobs().isEmpty())
    }
    @Test fun rollbackNeverRecursivelyDeletesAForeignFileAddedToItsDirectory() = withStore { db, edits, _ ->
        val folder = directory.newFolder("reserved")
        val foreign = File(folder, "user.txt").apply { writeText("user data") }
        val job = LibraryEdits.Journal("foreign", created = mutableListOf(
            LibraryEdits.Reservation(directory.root.path, folder.name, folder.path)))
        db.editDao().save(EditJob(job.id, Gson().toJson(job)))
        edits.recover(); edits.recover()
        assertEquals("user data", foreign.readText())
        assertEquals(1, db.editDao().jobs().size)
        assertTrue(foreign.delete())
        edits.recover()
        assertFalse(folder.exists())
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun aProviderDirectoryWithForeignChildrenIsNeverPassedToDelete() {
        val parent = "content://provider/tree/root/document/root"
        val folder = "content://provider/tree/root/document/folder"
        val entry = LibraryDocument(folder, "reserved", android.provider.DocumentsContract.Document.MIME_TYPE_DIR, 0, 0)
        val contents = mutableListOf(LibraryDocument("content://provider/tree/root/document/user", "user.txt", "text/plain", 5, 0))
        mockkConstructor(SafStorage::class)
        try {
            every { anyConstructed<SafStorage>().children(parent) } returns listOf(entry)
            every { anyConstructed<SafStorage>().children(folder) } answers { contents.toList() }
            every { anyConstructed<SafStorage>().stat(folder) } returns entry
            every { anyConstructed<SafStorage>().delete(folder) } returns true
            withStore { db, edits, _ ->
                val job = LibraryEdits.Journal("provider", created = mutableListOf(LibraryEdits.Reservation(parent, entry.name, folder)))
                db.editDao().save(EditJob(job.id, Gson().toJson(job)))
                edits.recover()
                verify(exactly = 0) { anyConstructed<SafStorage>().delete(any()) }
                assertEquals(1, db.editDao().jobs().size)
                contents.clear()
                edits.recover()
                verify(exactly = 1) { anyConstructed<SafStorage>().delete(folder) }
                assertTrue(db.editDao().jobs().isEmpty())
            }
        } finally { unmockkConstructor(SafStorage::class) }
    }
}
