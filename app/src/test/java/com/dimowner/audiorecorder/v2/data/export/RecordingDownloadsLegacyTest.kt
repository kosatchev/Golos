package com.dimowner.audiorecorder.v2.data.export

import android.app.Application
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.util.OnCopyListListener
import io.mockk.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class RecordingDownloadsLegacyTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var downloads: File
    private lateinit var exporter: RecordingDownloads
    private class Result : OnCopyListListener {
        var errors = 0
        var completed = 0
        var cancelRequested = false
        var onStart: () -> Unit = {}
        var onProgress: () -> Unit = {}
        override fun isCancel() = cancelRequested
        override fun onStartCopy(name: String) = onStart()
        override fun onCopyProgress(percent: Int) = onProgress()
        override fun onCanceled() = Unit
        override fun onCopyFinish(message: String) { completed++ }
        override fun onError(message: String) { errors++ }
    }
    @Before fun setup() {
        exporter = RecordingDownloads(ApplicationProvider.getApplicationContext<Application>())
        ShadowEnvironment.setExternalStoragePublicDirectory(temporary.newFolder("external").toPath())
        @Suppress("DEPRECATION")
        downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        check(downloads.mkdirs() || downloads.isDirectory)
    }
    @After fun cleanup() { unmockkAll() }
    private fun source() = temporary.newFile("meeting.wav").apply { writeBytes(ByteArray(150000) { (it % 251).toByte() }) }
    private fun export(source: File, result: Result) = exporter.download(listOf(source), emptyMap(), result)

    @Test fun aMissingPreparedSourceLeavesNoEmptyDestination() {
        val source = source()
        val unrelated = File(downloads, "keep.txt").apply { writeText("Keep") }
        val result = Result().apply { onStart = { assertTrue(source.delete()) } }
        val report = export(source, result)
        assertEquals(1, report.failed); assertEquals(0, report.copied)
        assertEquals(1, result.errors); assertEquals(0, result.completed)
        assertEquals(listOf(unrelated.name), downloads.listFiles()!!.map { it.name })
        assertEquals("Keep", unrelated.readText())
    }

    @Test fun sourceLossAfterValidationRemovesTheExclusivelyReservedFile() {
        val source = source()
        mockkStatic(Environment::class)
        every { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) } answers {
            assertTrue(source.delete()); downloads
        }
        val result = Result(); val report = export(source, result)
        assertEquals(1, report.failed); assertEquals(0, report.copied)
        assertTrue(downloads.listFiles()!!.isEmpty())
        assertEquals(1, result.errors)
    }

    @Test fun aCompleteCopyRetainsItsBytesAndReportsSuccess() {
        val source = source(); val result = Result(); val report = export(source, result)
        assertEquals(1, report.copied); assertEquals(0, report.failed)
        assertEquals(1, result.completed); assertEquals(0, result.errors)
        assertArrayEquals(source.readBytes(), File(downloads, source.name).readBytes())
    }

    @Test fun aNameCollisionKeepsTheExistingCopyAndUsesANewName() {
        val source = source()
        val existing = File(downloads, source.name).apply { writeText("Existing user file") }
        val result = Result(); val report = export(source, result)
        assertEquals(1, report.copied); assertEquals(0, report.failed)
        assertEquals("Existing user file", existing.readText())
        assertArrayEquals(source.readBytes(), File(downloads, "meeting (1).wav").readBytes())
        assertEquals(2, downloads.listFiles()!!.size)
    }

    @Test fun cancellationDuringCopyRemovesOnlyTheOwnedPartialFile() {
        val source = source()
        val existing = File(downloads, source.name).apply { writeText("Existing user file") }
        val result = Result().apply { onProgress = { cancelRequested = true } }
        val report = export(source, result)
        assertTrue(report.cancelled); assertEquals(0, report.copied); assertEquals(0, report.failed)
        assertEquals(0, result.completed); assertEquals(0, result.errors)
        assertEquals(listOf(existing.name), downloads.listFiles()!!.map { it.name })
        assertEquals("Existing user file", existing.readText())
    }

    @Test fun exhaustedNamesFailWithoutOverwritingOrDeletingAnyExistingFile() {
        val source = source()
        val existing = (0..32).map { i ->
            File(downloads, if (i == 0) source.name else "meeting ($i).wav").apply { writeText("Keep $i") }
        }
        val result = Result(); val report = export(source, result)
        assertEquals(1, report.failed); assertEquals(0, report.copied)
        assertEquals(33, downloads.listFiles()!!.size)
        existing.forEachIndexed { i, file -> assertEquals("Keep $i", file.readText()) }
    }
}
