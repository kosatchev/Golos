package com.dimowner.audiorecorder.v2.data.extensions

import java.io.File
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileReservationTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun concurrentImportAndRecordingWritersOwnDistinctFiles() {
        val directory = temporary.newFolder("recordings")
        val writers = 16
        val barrier = CyclicBarrier(writers)
        val pool = Executors.newFixedThreadPool(writers)
        try {
            val files = (1..writers).map { writer -> pool.submit<Pair<File, String>> {
                barrier.await(10, TimeUnit.SECONDS)
                val file = createFile(directory, "meeting.wav")
                val data = "audio from writer $writer"
                file.writeText(data)
                file to data
            } }.map { it.get(20, TimeUnit.SECONDS) }
            assertEquals(writers, files.map { it.first.canonicalPath }.toSet().size)
            files.forEach { (file, data) -> assertEquals(data, file.readText()) }
        } finally { pool.shutdownNow() }
    }

    @Test fun reservationsPreserveExistingAudioAndChooseTheNextSuffix() {
        val original = temporary.newFile("meeting.m4a").apply { writeText("original audio") }
        temporary.newFile("meeting-1.m4a").writeText("other audio")
        val reserved = createFile(temporary.root, original.name)
        assertEquals("meeting-2.m4a", reserved.name)
        assertEquals("original audio", original.readText())
        assertEquals("other audio", File(temporary.root, "meeting-1.m4a").readText())
    }
}
