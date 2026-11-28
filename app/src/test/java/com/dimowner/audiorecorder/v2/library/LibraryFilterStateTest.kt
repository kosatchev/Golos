package com.dimowner.audiorecorder.v2.library

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import io.mockk.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LibraryFilterStateTest {
    @Test fun folderPrivateAndPendingFiltersSurviveRepositoryRecreation() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val preferences = context.getSharedPreferences("recording_library", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val prefs = mockk<PrefsV2>(relaxed = true)
        val migration = mockk<LibraryMigrationStatus> { every { complete() } returns true }
        fun repository() = LibraryRepository(context, db, prefs, migration)
        try {
            repository().selectFolder("content://provider/document/folder")
            assertEquals("content://provider/document/folder", repository().selectedFolder.value)
            repository().showPendingOnly(true)
            assertNull(repository().selectedFolder.value)
            assertTrue(repository().pendingOnly.value)
            repository().selectFolder("")
            assertEquals("", repository().selectedFolder.value)
            assertFalse(repository().pendingOnly.value)
            repository().selectFolder(null)
            assertNull(repository().selectedFolder.value)
        } finally { db.close(); preferences.edit().clear().commit() }
    }
}
