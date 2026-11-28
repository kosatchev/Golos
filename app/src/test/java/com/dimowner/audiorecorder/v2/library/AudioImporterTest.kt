package com.dimowner.audiorecorder.v2.library

import android.app.Application
import android.content.ContentResolver
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import com.dimowner.audiorecorder.v2.audio.NotEnoughSpaceException
import com.dimowner.audiorecorder.v2.data.FileDataSource
import io.mockk.*
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AudioImporterTest {
    @get:Rule val directory = TemporaryFolder()
    private val context = mockk<Application>(relaxed = true)
    private val resolver = mockk<ContentResolver>()
    private val library = mockk<LibraryRepository>(relaxed = true)
    private val files = mockk<FileDataSource>()
    private val reader = mockk<ImportMetadataReader>()
    private val uri = Uri.parse("content://test/source")
    private fun setup(): Pair<AudioImporter, File> {
        val target = File(directory.root, "copied.wav")
        every { context.contentResolver } returns resolver
        every { context.filesDir } returns directory.root
        every { resolver.query(uri, any(), null, null, null) } answers {
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>("source.wav", 4L)) }
        }
        every { resolver.openInputStream(uri) } returns ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
        every { files.getAvailableSpace() } returns 1000
        every { files.createRecordFile("source.wav") } returns target
        every { reader.read(target) } returns AudioMetadata(1000, 8000, 1, 128000)
        return AudioImporter(context, library, files, reader) to target
    }
    @Test fun completedCopyIsRegisteredBeforeItsOwnershipChanges() = runTest {
        val (importer, target) = setup()
        coEvery { library.importAudio(target, any(), any(), any()) } coAnswers {
            arg<() -> Unit>(3).invoke(); 41L
        }
        assertEquals(41L, importer.import(uri, LibrarySnapshot(), true))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), target.readBytes())
    }
    @Test fun failedRegistrationRemovesOnlyTheUnregisteredCopy() = runTest {
        val (importer, target) = setup()
        val unrelated = directory.newFile("unrelated.wav")
        coEvery { library.importAudio(target, any(), any(), any()) } throws IOException("database refused")
        try { importer.import(uri, LibrarySnapshot(), true); fail() } catch (_: IOException) { }
        assertFalse(target.exists())
        assertTrue(unrelated.exists())
    }
    @Test fun knownInsufficientSpaceFailsBeforeOpeningOrCreatingFiles() = runTest {
        val (importer, target) = setup()
        every { files.getAvailableSpace() } returns 3
        try { importer.import(uri, LibrarySnapshot(), true); fail() } catch (_: NotEnoughSpaceException) { }
        assertFalse(target.exists())
        verify(exactly = 0) { resolver.openInputStream(any()) }
        verify(exactly = 0) { files.createRecordFile(any()) }
    }
}
