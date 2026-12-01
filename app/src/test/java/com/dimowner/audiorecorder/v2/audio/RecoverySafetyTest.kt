package com.dimowner.audiorecorder.v2.audio

import android.app.Application
import android.media.MediaExtractor
import io.mockk.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class RecoverySafetyTest {
    @get:Rule val temporary = TemporaryFolder()
    @After fun close() = unmockkAll()

    @Test fun failedRecoveryRetainsAllPreexistingFilesForBothContainerFamilies() {
        mockkConstructor(MediaExtractor::class)
        every { anyConstructed<MediaExtractor>().setDataSource(any<String>()) } throws IOException("Broken container")
        every { anyConstructed<MediaExtractor>().release() } just Runs
        for (extension in listOf("m4a", "3gp")) {
            val directory = temporary.newFolder(extension)
            val source = File(directory, "meeting.$extension").apply { writeText("Broken recording") }
            val protected = listOf("meeting_restored.$extension", "meeting_raw.aac", "meeting_raw.amr", "meeting.amr")
                .associateWith { "USER FILE: $it" }
            protected.forEach { (name, bytes) -> File(directory, name).writeText(bytes) }
            assertTrue(BrokenRecordRestorer().restoreFile(source.path) is BrokenRecordRestorer.RestoreResult.Failed)
            assertEquals("Broken recording", source.readText())
            protected.forEach { (name, bytes) -> assertEquals(bytes, File(directory, name).readText()) }
            assertEquals(protected.keys + source.name, directory.list()!!.toSet())
        }
    }

    @Test fun failedPublicationRetainsPreparedAudioAndTheExistingDestination() {
        val prepared = temporary.newFile("prepared.wav").apply { writeText("RECOVERED") }
        val destination = temporary.newFolder("occupied.wav")
        val existing = File(destination, "owner.txt").apply { writeText("KEEP") }
        assertThrows(IOException::class.java) { RecoveryFiles.replace(prepared, destination) }
        assertEquals("KEEP", existing.readText())
        assertEquals("RECOVERED", prepared.readText())
    }

    @Test fun missingOrEmptyPreparedAudioNeverReplacesTheOriginal() {
        val original = temporary.newFile("original.wav").apply { writeText("ORIGINAL") }
        for (prepared in listOf(File(temporary.root, "absent.wav"), temporary.newFile("empty.wav"))) {
            assertThrows(IOException::class.java) { RecoveryFiles.replace(prepared, original) }
            assertEquals("ORIGINAL", original.readText())
        }
    }

    @Test fun verifiedPublicationReplacesTheOriginalWithoutLeavingATemporaryCopy() {
        val original = temporary.newFile("original.wav").apply { writeText("BROKEN") }
        RecoveryFiles(original).use { work ->
            val prepared = work.create("wav").apply { writeText("RECOVERED") }
            RecoveryFiles.replace(prepared, original)
            assertEquals("RECOVERED", original.readText())
            assertFalse(prepared.exists())
        }
        assertEquals(listOf("original.wav"), temporary.root.list()!!.toList())
    }
}
