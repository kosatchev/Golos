package com.dimowner.audiorecorder.v2.transcription

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.audio.AudioDecoder
import com.dimowner.audiorecorder.util.OnCopyListener
import com.dimowner.audiorecorder.v2.data.export.downloadFile
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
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
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = android.app.Application::class)
class RecordingExportMediaTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var provider: DownloadsProvider
    @Before fun setup() {
        timber.log.Timber.plant(object : timber.log.Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                System.err.println(message)
            }
        })
        provider = DownloadsProvider().apply { directory = temporary.newFolder("downloads") }
        provider.attachInfo(ApplicationProvider.getApplicationContext<Context>(), ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
        mockkStatic(AudioDecoder::class)
        every { AudioDecoder.readRecordMime(any()) } returns "audio/wav"
    }
    @After fun cleanup() { unmockkStatic(AudioDecoder::class); timber.log.Timber.uprootAll() }
    private fun sources() = temporary.newFile("meeting.wav").apply { writeText("Audio bytes") } to
        temporary.newFile("meeting.txt").apply { writeText("Текст") }
    private class Result : OnCopyListener {
        var success = false; var error = false
        override fun isCancel() = false
        override fun onCopyProgress(percent: Int) = Unit
        override fun onCanceled() = Unit
        override fun onCopyFinish(message: String) { success = true }
        override fun onError(message: String) { error = true }
    }
    @Test fun aTxtNameCollisionKeepsTheSameNewBasenameForBothFiles() {
        val (audio, text) = sources()
        provider.seed("meeting.txt", "Existing user file")
        val result = Result()
        downloadRecordingPair(ApplicationProvider.getApplicationContext<Context>(), audio, text, result)
        assertTrue(result.success); assertFalse(result.error)
        val rows = provider.rows.values
        assertEquals(setOf("meeting.txt", "meeting (1).wav", "meeting (1).txt"), rows.map { it.name }.toSet())
        assertEquals("Текст", rows.single { it.name == "meeting (1).txt" }.file.readText())
        assertEquals("Existing user file", rows.single { it.name == "meeting.txt" }.file.readText())
        assertTrue(rows.all { !it.pending })
    }
    @Test fun textWriteFailureRemovesCreatedMediaRowsAndLeavesExistingFiles() {
        val (audio, text) = sources()
        provider.seed("unrelated.txt", "Keep")
        provider.failTextWrite = true
        val result = Result()
        downloadRecordingPair(ApplicationProvider.getApplicationContext<Context>(), audio, text, result)
        assertFalse(result.success); assertTrue(result.error)
        assertEquals(listOf("unrelated.txt"), provider.rows.values.map { it.name })
        assertEquals("Keep", provider.rows.values.single().file.readText())
    }

    @Test fun anInterruptedPendingAudioExportDoesNotBlockRetryOrGetOverwritten() {
        val (audio, _) = sources()
        val orphan = provider.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "meeting.wav")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        })
        provider.rows.getValue(orphan).file.writeText("Interrupted copy")
        val result = Result()
        downloadFile(ApplicationProvider.getApplicationContext<Context>(), audio, result)
        assertTrue(result.success); assertFalse(result.error)
        assertEquals(2, provider.rows.size)
        assertTrue(provider.rows.getValue(orphan).pending)
        assertEquals("Interrupted copy", provider.rows.getValue(orphan).file.readText())
        val complete = provider.rows.values.single { !it.pending }
        assertEquals("meeting (1).wav", complete.name)
        assertArrayEquals(audio.readBytes(), complete.file.readBytes())
    }

    @Test fun anExistingPublishedAudioCopyIsPreserved() {
        val (audio, _) = sources()
        provider.seed("meeting.wav", "Existing complete copy")
        val result = Result()
        downloadFile(ApplicationProvider.getApplicationContext<Context>(), audio, result)
        assertFalse(result.success); assertTrue(result.error)
        assertEquals(1, provider.rows.size)
        assertEquals("Existing complete copy", provider.rows.values.single().file.readText())
        assertFalse(provider.rows.values.single().pending)
    }

    class DownloadsProvider : ContentProvider() {
        data class Row(val name: String, val file: File, var pending: Boolean)
        lateinit var directory: File
        val rows = linkedMapOf<Uri, Row>()
        var failTextWrite = false
        private var counter = 0L
        fun seed(name: String, text: String) {
            val uri = insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            })
            rows.getValue(uri).file.writeText(text)
        }
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val requested = requireNotNull(values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME))
            var name = requested
            var attempt = 0
            while (rows.values.any { it.name == name }) {
                name = "${requested.substringBeforeLast('.')} (${++attempt}).${requested.substringAfterLast('.')}"
            }
            val result = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ++counter)
            rows[result] = Row(name, File(directory, counter.toString()).apply { createNewFile() }, values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 1)
            return result
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            val columns = projection ?: arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)
            val found = if (uri == MediaStore.Downloads.EXTERNAL_CONTENT_URI) rows.values.filter { row ->
                (selectionArgs?.firstOrNull()?.let { row.name == it } ?: true) &&
                    (!selection.orEmpty().contains(MediaStore.MediaColumns.IS_PENDING + " = 0") || !row.pending)
            } else listOfNotNull(rows[uri])
            return MatrixCursor(columns).apply { found.forEach { row -> addRow(columns.map { if (it == MediaStore.MediaColumns.DISPLAY_NAME) row.name else null }) } }
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            val row = rows[uri] ?: return 0
            row.pending = values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 1
            return 1
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            val row = rows.remove(uri) ?: return 0
            row.file.delete(); return 1
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val row = rows.getValue(uri)
            if (failTextWrite && row.name.endsWith(".txt")) throw IOException("Storage full")
            return ParcelFileDescriptor.open(row.file, ParcelFileDescriptor.parseMode(mode))
        }
    }
}
