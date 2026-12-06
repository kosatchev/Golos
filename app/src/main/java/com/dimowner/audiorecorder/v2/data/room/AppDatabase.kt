/*
* Copyright 2024 Dmytro Ponomarenko
*
* Licensed under the Apache License, Version 2.0 (the "License");
* you may not use this file except in compliance with the License.
* You may obtain a copy of the License at
*
*     http://www.apache.org/licenses/LICENSE-2.0
*
* Unless required by applicable law or agreed to in writing, software
* distributed under the License is distributed on an "AS IS" BASIS,
* WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
* See the License for the specific language governing permissions and
* limitations under the License.
*/

package com.dimowner.audiorecorder.v2.data.room

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.dimowner.audiorecorder.v2.library.LibraryDao
import com.dimowner.audiorecorder.v2.library.LibraryEntry
import com.dimowner.audiorecorder.v2.transcription.Transcript
import com.dimowner.audiorecorder.v2.transcription.TranscriptToken
import com.dimowner.audiorecorder.v2.transcription.TranscriptDao
import com.dimowner.audiorecorder.v2.transcription.BookmarkRow
import com.dimowner.audiorecorder.v2.transcription.BookmarkDao
import com.dimowner.audiorecorder.v2.editing.EditOrigin
import com.dimowner.audiorecorder.v2.editing.EditJob
import com.dimowner.audiorecorder.v2.editing.EditDao

const val DATABASE_NAME = "app_database"

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE records ADD COLUMN description TEXT NOT NULL DEFAULT ''")
    }
}

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("""
            CREATE TABLE IF NOT EXISTS library_entries (
                recordId INTEGER NOT NULL PRIMARY KEY,
                rootUri TEXT NOT NULL, folderUri TEXT NOT NULL, folderPath TEXT NOT NULL,
                sourcePath TEXT NOT NULL, documentUri TEXT NOT NULL, targetName TEXT NOT NULL,
                sha256 TEXT NOT NULL, state TEXT NOT NULL, error TEXT NOT NULL,
                available INTEGER NOT NULL, modified INTEGER NOT NULL,
                FOREIGN KEY(recordId) REFERENCES records(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
    }
}

val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("""CREATE TABLE IF NOT EXISTS transcripts (
            recordId INTEGER NOT NULL PRIMARY KEY, state TEXT NOT NULL, language TEXT NOT NULL,
            progress INTEGER NOT NULL, completedSamples INTEGER NOT NULL, text TEXT NOT NULL,
            sourceHash TEXT NOT NULL, sidecarPath TEXT NOT NULL, previousSidecarPath TEXT NOT NULL,
            fileError TEXT NOT NULL, error TEXT NOT NULL, batch INTEGER NOT NULL,
            FOREIGN KEY(recordId) REFERENCES records(id) ON UPDATE NO ACTION ON DELETE CASCADE
        )""".trimIndent())
    }
}

val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcripts ADD COLUMN phase TEXT NOT NULL DEFAULT 'preparing'")
        db.execSQL("CREATE TABLE IF NOT EXISTS edit_origins (recordId INTEGER NOT NULL PRIMARY KEY, audio TEXT NOT NULL, text TEXT NOT NULL, metadata TEXT NOT NULL, FOREIGN KEY(recordId) REFERENCES records(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE TABLE IF NOT EXISTS edit_jobs (id TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)")
    }
}

val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcripts ADD COLUMN audioDurationMs INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE transcripts ADD COLUMN engineId TEXT NOT NULL DEFAULT '${com.dimowner.audiorecorder.v2.transcription.SpeechModel.ID}'")
        db.execSQL("UPDATE transcripts SET audioDurationMs = COALESCE((SELECT duration FROM records WHERE records.id = transcripts.recordId), 0)")
        // Completed text/sidecars are immutable user data. Only incompatible unfinished checkpoints reset.
        db.execSQL("UPDATE transcripts SET text = '', completedSamples = 0, progress = 0, phase = 'preparing' WHERE state != 'done'")
    }
}

val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcripts ADD COLUMN alignmentJson TEXT NOT NULL DEFAULT ''")
        db.execSQL("""CREATE TABLE IF NOT EXISTS transcript_tokens (
            recordId INTEGER NOT NULL, position INTEGER NOT NULL, tokenId INTEGER NOT NULL,
            text TEXT NOT NULL, startMs INTEGER NOT NULL, endMs INTEGER NOT NULL,
            PRIMARY KEY(recordId, position),
            FOREIGN KEY(recordId) REFERENCES transcripts(recordId) ON UPDATE NO ACTION ON DELETE CASCADE
        )""")
    }
}

val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS audio_bookmarks (
            recordId INTEGER NOT NULL, id TEXT NOT NULL, timeMs INTEGER NOT NULL, comment TEXT NOT NULL,
            PRIMARY KEY(recordId, id),
            FOREIGN KEY(recordId) REFERENCES records(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
    }
}

val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS `transcript_search` USING FTS4(`text` TEXT NOT NULL, content=`transcripts`, tokenize=unicode61)")
        db.execSQL("INSERT INTO transcript_search(transcript_search) VALUES('rebuild')")
    }
}

val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcripts ADD COLUMN alignmentRevision INTEGER NOT NULL DEFAULT 0")
        db.execSQL("""CREATE TABLE IF NOT EXISTS transcript_fragment_jobs (
            recordId INTEGER NOT NULL PRIMARY KEY, requestId TEXT NOT NULL,
            sourceHash TEXT NOT NULL, sourceAdded INTEGER NOT NULL, sourceDurationMs INTEGER NOT NULL,
            rangesJson TEXT NOT NULL, textRevision TEXT NOT NULL, state TEXT NOT NULL,
            progress INTEGER NOT NULL, audioDurationMs INTEGER NOT NULL, batch INTEGER NOT NULL,
            error TEXT NOT NULL, FOREIGN KEY(recordId) REFERENCES records(id) ON UPDATE NO ACTION ON DELETE CASCADE
        )""")
    }
}

// Room emits FTS sync triggers with the FTS table; its content table must already exist.
@Database(entities = [com.dimowner.audiorecorder.v2.transcription.TranscriptFragmentJob::class, RecordEntity::class, LibraryEntry::class, Transcript::class, TranscriptToken::class, BookmarkRow::class, EditOrigin::class, EditJob::class, com.dimowner.audiorecorder.v2.transcription.TranscriptSearchDocument::class], version = 10, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {

    abstract fun recordDao(): RecordDao
    abstract fun libraryDao(): LibraryDao
    abstract fun transcriptFragmentDao(): com.dimowner.audiorecorder.v2.transcription.TranscriptFragmentDao
    abstract fun transcriptDao(): TranscriptDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun editDao(): EditDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DATABASE_NAME
                )
                    .addCallback(object : RoomDatabase.Callback() {
                        override fun onOpen(db: SupportSQLiteDatabase) {
                            for (phase in listOf("BEFORE", "AFTER"))
                                db.execSQL("DROP TRIGGER IF EXISTS room_fts_content_sync_transcript_search_${phase}_UPDATE")
                            db.execSQL("CREATE TRIGGER room_fts_content_sync_transcript_search_BEFORE_UPDATE BEFORE UPDATE ON transcripts WHEN OLD.text IS NOT NEW.text BEGIN DELETE FROM transcript_search WHERE docid=OLD.rowid; END")
                            db.execSQL("CREATE TRIGGER room_fts_content_sync_transcript_search_AFTER_UPDATE AFTER UPDATE ON transcripts WHEN OLD.text IS NOT NEW.text BEGIN INSERT INTO transcript_search(docid,text) VALUES(NEW.rowid,NEW.text); END")
                        }
                    })
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
