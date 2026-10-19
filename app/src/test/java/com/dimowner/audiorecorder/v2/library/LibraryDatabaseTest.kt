package com.dimowner.audiorecorder.v2.library

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.MIGRATION_2_3
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class LibraryDatabaseTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun migrationPreservesExistingRecordAndValidatesNewSchema() {
        val name = "library-migration-test"
        context.deleteDatabase(name)
        val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name).callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("""CREATE TABLE records (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL,
                        duration INTEGER NOT NULL, created INTEGER NOT NULL, added INTEGER NOT NULL,
                        removed INTEGER NOT NULL, path TEXT NOT NULL, format TEXT NOT NULL,
                        size INTEGER NOT NULL, sampleRate INTEGER NOT NULL, channelCount INTEGER NOT NULL,
                        bitrate INTEGER NOT NULL, isBookmarked INTEGER NOT NULL,
                        isWaveformProcessed INTEGER NOT NULL, isMovedToRecycle INTEGER NOT NULL,
                        amps TEXT NOT NULL, description TEXT NOT NULL DEFAULT ''
                    )""")
                    db.execSQL("INSERT INTO records VALUES (1, 'Existing', 1000, 1, 1, 0, '/old.wav', 'wav', 42, 16000, 1, 0, 1, 0, 0, '', 'Keep note')")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build())
        helper.writableDatabase
        helper.close()
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(MIGRATION_2_3).allowMainThreadQueries().build()
        try {
            val record = db.recordDao().getRecordById(1)!!
            assertEquals("Keep note", record.description)
            assertTrue(record.isBookmarked)
            assertEquals("/old.wav", record.path)
            assertTrue(db.libraryDao().all().isEmpty())
            db.libraryDao().save(LibraryEntry(1, "root", "folder", ""))
            assertEquals(1, db.libraryDao().all().size)
            db.recordDao().deleteRecordById(1)
            assertTrue(db.libraryDao().all().isEmpty())
        } finally { db.close(); context.deleteDatabase(name) }
    }
}
