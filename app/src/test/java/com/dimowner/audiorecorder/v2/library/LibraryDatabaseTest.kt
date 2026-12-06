package com.dimowner.audiorecorder.v2.library

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.MIGRATION_2_3
import com.dimowner.audiorecorder.v2.data.room.MIGRATION_3_4
import com.dimowner.audiorecorder.v2.data.room.MIGRATION_4_5
import com.dimowner.audiorecorder.v2.data.room.MIGRATION_7_8
import com.dimowner.audiorecorder.v2.data.room.MIGRATION_8_9
import com.dimowner.audiorecorder.v2.data.room.MIGRATION_9_10
import com.dimowner.audiorecorder.v2.data.room.MIGRATION_6_7
import com.dimowner.audiorecorder.v2.data.room.MIGRATION_5_6
import com.dimowner.audiorecorder.v2.transcription.Transcript
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LibraryDatabaseTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun createRecords(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE records (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL,
            duration INTEGER NOT NULL, created INTEGER NOT NULL, added INTEGER NOT NULL,
            removed INTEGER NOT NULL, path TEXT NOT NULL, format TEXT NOT NULL,
            size INTEGER NOT NULL, sampleRate INTEGER NOT NULL, channelCount INTEGER NOT NULL,
            bitrate INTEGER NOT NULL, isBookmarked INTEGER NOT NULL,
            isWaveformProcessed INTEGER NOT NULL, isMovedToRecycle INTEGER NOT NULL,
            amps TEXT NOT NULL, description TEXT NOT NULL DEFAULT ''
        )""")
    }

    @Test fun freshDatabaseCreatesWorkingTranscriptIndexAndCascade() {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            db.openHelper.writableDatabase.execSQL("INSERT INTO records VALUES (1, 'Synthetic', 1000, 1, 1, 0, '/fixture.wav', 'wav', 42, 16000, 1, 0, 0, 0, 0, '', '')")
            fun indexed(word: String): List<Long> = db.query(SimpleSQLiteQuery(
                "SELECT docid FROM transcript_search WHERE transcript_search MATCH ?", arrayOf(word))).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) }
            }
            db.transcriptDao().save(Transcript(1, state = Transcript.DONE, text = "First"))
            assertEquals(listOf(1L), indexed("First"))
            db.transcriptDao().save(Transcript(1, state = Transcript.DONE, text = "Second"))
            assertTrue(indexed("First").isEmpty())
            assertEquals(listOf(1L), indexed("Second"))
            db.recordDao().deleteRecordById(1)
            assertNull(db.transcriptDao().get(1))
            assertTrue(indexed("Second").isEmpty())
        } finally { db.close() }
    }

    @Test fun migrationPreservesExistingRecordAndValidatesNewSchema() {
        val name = "library-migration-test"
        context.deleteDatabase(name)
        val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name).callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    createRecords(db)
                    db.execSQL("INSERT INTO records VALUES (1, 'Existing', 1000, 1, 1, 0, '/old.wav', 'wav', 42, 16000, 1, 0, 1, 0, 0, '', 'Keep note')")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build())
        helper.writableDatabase
        helper.close()
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10).allowMainThreadQueries().build()
        try {
            val record = db.recordDao().getRecordById(1)!!
            assertEquals("Keep note", record.description)
            assertTrue(record.isBookmarked)
            assertEquals("/old.wav", record.path)
            assertTrue(db.libraryDao().all().isEmpty())
            db.libraryDao().save(LibraryEntry(1, "root", "folder", ""))
            assertEquals(1, db.libraryDao().all().size)
            db.transcriptDao().save(Transcript(1, language = "ru"))
            db.recordDao().deleteRecordById(1)
            assertTrue(db.libraryDao().all().isEmpty())
            assertNull(db.transcriptDao().get(1))
        } finally { db.close(); context.deleteDatabase(name) }
    }
    @Test fun engineMigrationKeepsFinishedTextAndResetsOnlyIncompatiblePartialWork() {
        val name = "speech-v5-migration-test"
        context.deleteDatabase(name)
        val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name).callback(object : SupportSQLiteOpenHelper.Callback(5) {
                override fun onCreate(sql: SupportSQLiteDatabase) {
                    createRecords(sql)
                    for (id in 1..2) sql.execSQL("INSERT INTO records VALUES ($id, 'Existing', 60000, 1, 1, 0, '/old$id.wav', 'wav', 42, 16000, 1, 0, 1, 0, 0, '', 'Keep note')")
                    MIGRATION_2_3.migrate(sql); MIGRATION_3_4.migrate(sql); MIGRATION_4_5.migrate(sql)
                    sql.execSQL("INSERT INTO transcripts VALUES (1, 'done', 'ru', 100, 960000, 'Готовый текст', 'old', '/old1.txt', '', '', '', 1, 'saving')")
                    sql.execSQL("INSERT INTO transcripts VALUES (2, 'queued', 'ru', 50, 480000, 'partial', 'old', '', '', '', '', 2, 'recognizing')")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build())
        helper.writableDatabase; helper.close()
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name).addMigrations(MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10)
            .allowMainThreadQueries().build()
        try {
            val done = db.transcriptDao().get(1)!!
            assertEquals("Готовый текст", done.text)
            assertEquals("/old1.txt", done.sidecarPath)
            assertEquals(com.dimowner.audiorecorder.v2.transcription.SpeechModel.ID, done.engineId)
            assertEquals(60000L, done.audioDurationMs)
            val partial = db.transcriptDao().get(2)!!
            assertEquals(Transcript.QUEUED, partial.state)
            assertEquals("", partial.text)
            assertEquals(0L, partial.completedSamples)
            assertEquals(0, partial.progress)
            assertEquals("preparing", partial.phase)
            assertEquals("Keep note", db.recordDao().getRecordById(2)!!.description)
        } finally { db.close(); context.deleteDatabase(name) }
    }

    @Test fun bookmarkMigrationKeepsExistingAlignmentAndAddsAnIndependentCascadingCache() {
        val name = "bookmarks-v7-migration-test"
        context.deleteDatabase(name)
        val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name).callback(object : SupportSQLiteOpenHelper.Callback(7) {
                override fun onCreate(sql: SupportSQLiteDatabase) {
                    createRecords(sql)
                    sql.execSQL("INSERT INTO records VALUES (1, 'Existing', 1000, 1, 1, 0, '/old.wav', 'wav', 42, 16000, 1, 0, 1, 0, 0, '', 'note')")
                    MIGRATION_2_3.migrate(sql); MIGRATION_3_4.migrate(sql); MIGRATION_4_5.migrate(sql)
                    MIGRATION_5_6.migrate(sql); MIGRATION_6_7.migrate(sql)
                    sql.execSQL("INSERT INTO transcripts (recordId,state,language,progress,completedSamples,text,sourceHash,sidecarPath,previousSidecarPath,fileError,error,batch,alignmentJson) VALUES (1,'done','ru',100,16000,'existing','hash','/old.golos.json','','','',1,'metadata')")
                    sql.execSQL("INSERT INTO transcript_tokens VALUES (1,0,42,'token',100,200)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build())
        helper.writableDatabase; helper.close()
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name).addMigrations(MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10).allowMainThreadQueries().build()
        try {
            assertEquals("metadata", db.transcriptDao().get(1)!!.alignmentJson)
            assertEquals(42, db.transcriptDao().tokenRows(1).single().tokenId)
            val mark = com.dimowner.audiorecorder.v2.transcription.AudioBookmark("a", 100, "note")
            db.bookmarkDao().replace(1, listOf(mark))
            db.transcriptDao().delete(1)
            assertEquals(mark, db.bookmarkDao().get(1).single().bookmark())
            db.recordDao().deleteRecordById(1)
            assertTrue(db.bookmarkDao().get(1).isEmpty())
        } finally { db.close(); context.deleteDatabase(name) }
    }

}
