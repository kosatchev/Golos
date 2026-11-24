package com.dimowner.audiorecorder.v2.transcription

import com.dimowner.audiorecorder.util.OnCopyListener
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CancellationException

class RecordingExportTest {
    @get:Rule val temporary = TemporaryFolder()
    private class Target(private val fail: Boolean = false) : ExportTarget {
        val bytes = ByteArrayOutputStream()
        var published = false
        var deleted = false
        override fun output() = if (fail) throw IOException("Full device") else bytes
        override fun publish() { published = true }
        override fun delete() { deleted = true }
    }
    private fun sources() = temporary.newFile("meeting.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) } to
        temporary.newFile("meeting.txt").apply { writeText("Привет!", Charsets.UTF_8) }

    @Test fun publishesAudioAndUtf8TextOnlyAfterBothAreWritten() {
        val (audio, text) = sources()
        val targets = listOf(Target(), Target())
        copyRecordingPair(audio, text, targets, null)
        assertArrayEquals(audio.readBytes(), targets[0].bytes.toByteArray())
        assertEquals("Привет!", targets[1].bytes.toString("UTF-8"))
        assertTrue(targets.all { it.published && !it.deleted })
    }
    @Test fun failedTextWriteRemovesBothCopies() {
        val (audio, text) = sources()
        val targets = listOf(Target(), Target(fail = true))
        assertThrows(IOException::class.java) { copyRecordingPair(audio, text, targets, null) }
        assertTrue(targets.all { it.deleted && !it.published })
    }
    @Test fun cancellationAfterAudioCopyRemovesBothCopies() {
        val (audio, text) = sources()
        val targets = listOf(Target(), Target())
        var cancel = false
        val listener = object : OnCopyListener {
            override fun isCancel() = cancel
            override fun onCopyProgress(percent: Int) { cancel = true }
            override fun onCanceled() = Unit
            override fun onCopyFinish(message: String) = Unit
            override fun onError(message: String) = Unit
        }
        assertThrows(CancellationException::class.java) { copyRecordingPair(audio, text, targets, listener) }
        assertTrue(targets.all { it.deleted && !it.published })
    }
}
