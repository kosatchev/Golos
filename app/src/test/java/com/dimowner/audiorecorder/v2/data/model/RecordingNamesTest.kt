package com.dimowner.audiorecorder.v2.data.model

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecordingNamesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun unicodeNamesAndTheirDocumentsFitOnDiskIncludingPartSuffixes() {
        for (raw in listOf("界".repeat(100), "🎙".repeat(100), "я".repeat(180))) {
            for (suffix in listOf("", "_1", "_123-32", " (01234567-89ab-cdef-0123-456789abcdef)")) {
                val name = safeRecordingName(raw, suffix)
                assertTrue(name.toByteArray(Charsets.UTF_8).size <= MAX_RECORDING_NAME_BYTES)
                assertTrue(name.length <= MAX_RECORDING_NAME_LENGTH)
                assertTrue(name.endsWith(suffix))
                val directory = temporary.newFolder()
                assertTrue(File(directory, "$name.wav").createNewFile())
                assertTrue(File(directory, "$name.wav.golos").createNewFile())
                val duplicate = com.dimowner.audiorecorder.v2.data.extensions.createFile(directory, "$name.wav")
                assertTrue(File(directory, duplicate.name + ".golos").createNewFile())
                assertTrue(duplicate.nameWithoutExtension.toByteArray(Charsets.UTF_8).size <= 240)
                assertEquals(name, name.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8))
            }
        }
    }

    @Test fun unsafeOrEmptyTextCannotEscapeTheRecordingDirectory() {
        assertEquals(".._folder_title", safeRecordingName("../folder:title"))
        for (raw in listOf("", " ", ".", "..")) {
            assertEquals("Record", safeRecordingName(raw))
        }
        assertEquals("Meeting_12", safeRecordingName("Meeting", "_12"))
    }
}
