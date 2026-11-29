package com.dimowner.audiorecorder.v2.data.export

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.util.OnCopyListListener
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class RecordingExporterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val library = mockk<LibraryRepository>()
    private val downloads = mockk<RecordingDownloads>()
    private val listener = mockk<OnCopyListListener>(relaxed = true) { every { isCancel } returns false }
    private val exporter = RecordingExporter(context, library, downloads)
    private fun prepare(id: Long, directory: File): ExportSnapshot {
        assertTrue(directory.mkdirs())
        return ExportSnapshot(File(directory, "$id.wav").apply { writeText("audio$id") },
            File(directory, "$id.txt").apply { writeText("text$id") })
    }
    @Test fun partialPreparationExportsTheOtherIdsAndReportsActualFailureWithoutLeakingSnapshots() = runBlocking {
        var snapshot: ExportSnapshot? = null
        coEvery { library.prepareExport(7, any(), any()) } coAnswers { prepare(7, arg(1)).also { snapshot = it } }
        coEvery { library.prepareExport(9, any(), any()) } throws SecurityException("revoked URI")
        every { downloads.download(any(), any(), any()) } answers {
            val audio = firstArg<List<File>>().single()
            assertEquals("audio7", audio.readText())
            assertEquals("text7", secondArg<Map<File, File>>().getValue(audio).readText())
            ExportReport(1, 0, false)
        }
        assertEquals(ExportReport(1, 1, false), exporter.export(listOf(7, 9, 7), listener))
        assertFalse(snapshot!!.audio.exists()); assertFalse(snapshot!!.text!!.exists())
        coVerify(exactly = 1) { library.prepareExport(7, any(), any()) }
        verify(exactly = 1) { listener.onError(any()) }
        verify(exactly = 0) { listener.onCopyFinish(any()) }
    }
    @Test fun cancellationDuringPreparationRemovesOnlyTheOwnedSnapshotAndNeverStartsDownloads() = runBlocking {
        lateinit var partial: File
        coEvery { library.prepareExport(7, any(), any()) } coAnswers {
            val directory = arg<File>(1).apply { mkdirs() }
            partial = File(directory, "partial.wav").apply { writeText("partial") }
            throw CancellationException()
        }
        try { exporter.export(listOf(7), listener); fail("Expected cancellation") } catch (_: CancellationException) {}
        assertFalse(partial.exists())
        verify(exactly = 0) { downloads.download(any(), any(), any()) }
        verify(exactly = 1) { listener.onCanceled() }
    }
}
