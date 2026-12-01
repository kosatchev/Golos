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

    @Test fun sharedUnicodeImportLeavesRoomForItsTranscriptDocument() = runTest {
        val (importer, _) = setup()
        val name = "界".repeat(75) + ".wav"
        every { resolver.query(uri, any(), null, null, null) } answers {
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(name, 4L)) }
        }
        every { reader.read(any()) } returns AudioMetadata(1000, 8000, 1, 128000)
        val copied = slot<File>()
        coEvery { library.importAudio(capture(copied), any(), any(), any()) } coAnswers {
            arg<() -> Unit>(3).invoke(); 41L
        }
        assertEquals(41L, importer.import(uri, LibrarySnapshot(), false))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), copied.captured.readBytes())
        assertTrue(File(copied.captured.path + ".golos").createNewFile())
        assertTrue(TransferNames.reserved(copied.captured.name))
        assertEquals(copied.captured.name, copied.captured.name.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8))
    }

    @Test fun pickerUnicodeImportAndItsDuplicateBothSupportTranscriptDocuments() = runTest {
        val (importer, _) = setup()
        val name = "界".repeat(80) + ".wav"
        every { resolver.query(uri, any(), null, null, null) } answers {
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(name, 4L)) }
        }
        every { resolver.openInputStream(uri) } answers { ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) }
        every { files.createRecordFile(any()) } answers {
            com.dimowner.audiorecorder.v2.data.extensions.createFile(directory.root, firstArg())
        }
        every { reader.read(any()) } returns AudioMetadata(1000, 8000, 1, 128000)
        val copied = mutableListOf<File>()
        coEvery { library.importAudio(capture(copied), any(), any(), any()) } coAnswers {
            arg<() -> Unit>(3).invoke(); copied.size.toLong()
        }
        importer.import(uri, LibrarySnapshot(), true)
        importer.import(uri, LibrarySnapshot(), true)
        assertEquals(2, copied.map { it.name }.toSet().size)
        copied.forEach { audio ->
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), audio.readBytes())
            assertTrue(File(audio.path + ".golos").createNewFile())
        }
    }
}
