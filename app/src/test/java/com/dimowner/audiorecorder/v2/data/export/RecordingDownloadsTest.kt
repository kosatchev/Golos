package com.dimowner.audiorecorder.v2.data.export

import android.app.Application
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.audio.AudioDecoder
import com.dimowner.audiorecorder.util.OnCopyListener
import io.mockk.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class RecordingDownloadsTest {
    @get:Rule val temporary = TemporaryFolder()
    private val resolver = mockk<ContentResolver>(relaxed = true)
    private val uri = Uri.parse("content://media/external/downloads/123")
    private lateinit var context: Context
    private lateinit var inserted: ContentValues
    private val events = mutableListOf<String>()
    private var opened = false
    private var publishCount = 1
    private val output = object : ByteArrayOutputStream() {
        var closed = false
        var failWrite = false
        var failFlush = false
        var failClose = false
        override fun write(bytes: ByteArray, offset: Int, count: Int) {
            assertEquals(1, inserted.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
            assertFalse(closed)
            events += "write"
            if (failWrite) throw IOException("No space left on device")
            super.write(bytes, offset, count)
        }
        override fun flush() {
            if (failFlush) throw IOException("Flush refused")
        }
        override fun close() {
            closed = true; events += "close"
            if (failClose) throw IOException("Close refused")
            super.close()
        }
    }
    private class Result : OnCopyListener {
        var success = 0; var errors = 0; var cancelled = 0
        var cancelRequested = false
        var onProgress: () -> Unit = {}
        val progress = mutableListOf<Int>()
        override fun isCancel() = cancelRequested
        override fun onCopyProgress(percent: Int) { progress += percent; onProgress() }
        override fun onCanceled() { cancelled++ }
        override fun onCopyFinish(message: String) { success++ }
        override fun onError(message: String) { errors++ }
    }

    @Before fun setup() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        context = object : ContextWrapper(app) { override fun getContentResolver() = resolver }
        every { resolver.query(any(), any(), any(), any(), any()) } returns null
        every { resolver.query(any(), any(), any(), any(), any(), any()) } returns null
        every { resolver.insert(any(), any()) } answers {
            inserted = ContentValues(secondArg<ContentValues>()); events += "reserve"; uri
        }
        every { resolver.openOutputStream(uri, "wt") } answers { opened = true; output }
        every { resolver.update(uri, any(), null, null) } answers {
            assertTrue(output.closed)
            assertEquals(0, secondArg<ContentValues>().getAsInteger(MediaStore.MediaColumns.IS_PENDING))
            events += "publish"; publishCount
        }
        every { resolver.delete(uri, null, null) } answers {
            if (opened) assertTrue(output.closed)
            events += "delete"; 1
        }
        mockkStatic(AudioDecoder::class)
        every { AudioDecoder.readRecordMime(any()) } returns "audio/wav"
    }
    @After fun cleanup() { unmockkAll() }
    private fun source() = temporary.newFile("meeting.wav").apply { writeBytes(ByteArray(150000) { (it % 251).toByte() }) }

    @Test fun completedAudioIsPublishedOnlyAfterTheStreamCloses() {
        val source = source(); val result = Result()
        downloadFile(context, source, result)
        assertArrayEquals(source.readBytes(), output.toByteArray())
        assertEquals(listOf("close", "publish"), events.takeLast(2))
        assertEquals(1, result.success); assertEquals(0, result.errors); assertEquals(0, result.cancelled)
        assertEquals(100, result.progress.last())
        assertTrue(result.progress.all { it in 0..100 })
        verify(exactly = 0) { resolver.delete(any(), any(), any()) }
    }

    @Test fun writeFailureClosesTheStreamBeforeDeletingTheUnpublishedCopy() {
        output.failWrite = true
        val result = Result(); downloadFile(context, source(), result)
        assertEquals(listOf("close", "delete"), events.takeLast(2))
        assertEquals(1, result.errors); assertEquals(0, result.success)
        assertFalse("publish" in events)
    }

    @Test fun flushFailureClosesAndDeletesTheUnpublishedCopy() {
        output.failFlush = true
        val result = Result(); downloadFile(context, source(), result)
        assertEquals(listOf("close", "delete"), events.takeLast(2))
        assertEquals(1, result.errors); assertEquals(0, result.success)
        assertFalse("publish" in events)
    }

    @Test fun closeFailurePreventsPublicationAndDeletesTheCopy() {
        output.failClose = true
        val result = Result(); downloadFile(context, source(), result)
        assertEquals(listOf("close", "delete"), events.takeLast(2))
        assertEquals(1, result.errors); assertEquals(0, result.success)
        assertFalse("publish" in events)
    }

    @Test fun refusedOutputRemovesTheReservation() {
        every { resolver.openOutputStream(uri, "wt") } returns null
        val result = Result(); downloadFile(context, source(), result)
        assertEquals(listOf("reserve", "delete"), events)
        assertEquals(1, result.errors); assertEquals(0, result.success)
    }

    @Test fun failedPublicationIsReportedAndTheClosedCopyIsRemoved() {
        publishCount = 0
        val result = Result(); downloadFile(context, source(), result)
        assertEquals(listOf("close", "publish", "delete"), events.takeLast(3))
        assertEquals(1, result.errors); assertEquals(0, result.success)
    }

    @Test fun cancellationDuringCopyClosesAndRemovesOnlyTheOwnedDestination() {
        val result = Result().apply { onProgress = { cancelRequested = true } }
        downloadFile(context, source(), result)
        assertEquals(listOf("close", "delete"), events.takeLast(2))
        assertEquals(1, result.cancelled); assertEquals(0, result.success); assertEquals(0, result.errors)
        assertFalse("publish" in events)
        verify(exactly = 1) { resolver.delete(uri, null, null) }
    }

    @Test fun cancellationBeforeCopyCreatesNoReservation() {
        val result = Result().apply { cancelRequested = true }
        downloadFile(context, source(), result)
        assertTrue(events.isEmpty())
        assertEquals(1, result.cancelled); assertEquals(0, result.success); assertEquals(0, result.errors)
    }

    @Test fun aStaleMediaStorePathIsRetriedWithAUniquePendingName() {
        val names = mutableListOf<String>()
        every { resolver.insert(any(), any()) } answers {
            inserted = ContentValues(secondArg<ContentValues>())
            assertEquals(1, inserted.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
            names += inserted.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
            if (names.size == 1) throw android.database.sqlite.SQLiteConstraintException("Stale path")
            events += "reserve"; uri
        }
        val result = Result(); downloadFile(context, source(), result)
        assertEquals(listOf("meeting.wav", "meeting (1).wav"), names)
        assertEquals(1, result.success); assertEquals(0, result.errors)
    }
}
