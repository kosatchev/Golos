package com.dimowner.audiorecorder.v2.transcription

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class BundledSpeechModelTest {
    @get:Rule val temp = TemporaryFolder()
    private val content = "GGUF verified model".toByteArray()
    private fun installer() = BundledSpeechModel(temp.root, SpeechAsset("new.gguf", content.size.toLong(),
        MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }))
    @Test fun successfulInstallVerifiesAndReusesModel() {
        val old = temp.newFile("existing.gguf").apply { writeText("old model") }
        val unrelated = temp.newFile("recording.wav").apply { writeText("user audio") }
        val store = installer()
        assertArrayEquals(content, store.install({ content.inputStream() }, {}).readBytes())
        assertTrue(old.exists())
        assertEquals("user audio", unrelated.readText())
        store.install({ throw AssertionError("Installed model must be reused") }, {})
        assertFalse(File(temp.root, "new.gguf.installing").exists())
    }
    @Test fun wrongChecksumDoesNotPublishCorruptCopy() {
        val old = temp.newFile("existing.gguf").apply { writeText("old model") }
        assertThrows(IOException::class.java) { installer().install({ ByteArray(content.size).inputStream() }, {}) }
        assertTrue(old.exists())
        assertFalse(File(temp.root, "new.gguf").exists())
        assertFalse(File(temp.root, "new.gguf.installing").exists())
    }
    @Test fun cancelledCopyRetainsExistingModelAndCleansStagingFile() {
        val old = temp.newFile("existing.gguf").apply { writeText("old model") }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            installer().install({ content.inputStream() }, { if (++checks == 3) throw CancellationException() })
        }
        assertTrue(old.exists())
        assertFalse(File(temp.root, "new.gguf").exists())
        assertFalse(File(temp.root, "new.gguf.installing").exists())
    }
}
