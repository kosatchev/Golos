package com.dimowner.audiorecorder.v2.editing

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dimowner.audiorecorder.v2.audio.readDescription
import com.dimowner.audiorecorder.v2.data.room.*
import com.dimowner.audiorecorder.v2.library.SafStorage
import com.dimowner.audiorecorder.v2.transcription.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LibraryMetadataInstrumentedTest {
    private lateinit var directory: File
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var audio: File
    private var id = 0L
    @Before fun setup() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        directory = File(app.cacheDir, "metadata-test-${UUID.randomUUID()}").apply { check(mkdir()) }
        // Isolate recovery's cache cleanup from any pending edits belonging to the user.
        context = object : ContextWrapper(app) {
            override fun getCacheDir() = File(directory, "cache").apply { mkdirs() }
        }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        audio = File(directory, "meeting.wav")
        RandomAccessFile(audio, "rw").use { out ->
            WaveFile.header(out, WaveFile.pcmFormat(8000, 1), 48000)
            out.write(ByteArray(48000) { (it % 251).toByte() })
        }
        id = db.recordDao().insertRecord(RecordEntity(name = "meeting", duration = 3000, created = 1,
            added = 1, removed = Long.MAX_VALUE, path = audio.path, format = "wav", size = audio.length(),
            sampleRate = 8000, channelCount = 1, bitrate = 128000, isBookmarked = false,
            isWaveformProcessed = true, isMovedToRecycle = false, amps = intArrayOf(1, 2, 3)))
        TranscriptFiles(context, db).updateBookmarks(id, listOf(AudioBookmark("one", 500)))
    }
    @After fun cleanup() { db.close(); directory.deleteRecursively() }

    @Test fun embeddedCommentAndItsRemovalKeepTheDocumentReadable() {
        val edits = LibraryEdits(context, db, SafStorage(context))
        val before = requireNotNull(TranscriptFiles(context, db).readDocument(id))
        assertTrue(edits.updateDescription(id, "Phone note", true))
        assertEquals("Phone note", audio.readDescription())
        val updated = requireNotNull(TranscriptFiles(context, db).readDocument(id))
        assertEquals(before.copy(sourceHash = SafStorage(context).digest(audio.path)), updated)
        assertTrue(edits.updateDescription(id, "Room only", false))
        assertEquals("", audio.readDescription())
        assertEquals(before.bookmarks, TranscriptFiles(context, db).readDocument(id)!!.bookmarks)
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun permanentDeletionRemovesTheArchivedOriginalAndDocument() {
        val edits = LibraryEdits(context, db, SafStorage(context))
        edits.apply(id, 500, AudioEditAction.KEEP_RANGE, end = 2500) {}
        val origin = requireNotNull(db.editDao().origin(id))
        assertTrue(edits.deleteRecord(id) {
            File(db.recordDao().getRecordById(id)!!.path).delete()
            TranscriptFiles(context, db).delete(id)
            true
        })
        assertFalse(File(origin.audio).exists())
        assertFalse(File(origin.text).exists())
        assertNull(db.recordDao().getRecordById(id))
        assertTrue(db.editDao().jobs().isEmpty())
    }
}
