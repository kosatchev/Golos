package com.dimowner.audiorecorder.v2.library

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AudioLocationTest {
    @Test fun encodedDocumentIdentityIsRetainedWithoutFilePathInference() {
        val value = "content://provider/tree/opaque%3Aroot/document/opaque%3Aaudio%2Fone.wav"
        val location = AudioLocation.parse(value)
        assertTrue(location is AudioLocation.Document)
        assertEquals(value, location.value)
        assertEquals(value, (location as AudioLocation.Document).uri.toString())
    }
    @Test fun plainAndFileUriLocationsAreLocalAndUnknownSchemesAreRejected() {
        assertEquals("/audio/a b.wav", (AudioLocation.parse("file:///audio/a%20b.wav") as AudioLocation.LocalFile).file.path)
        assertTrue(AudioLocation.parse("/audio/one.wav") is AudioLocation.LocalFile)
        assertThrows(IllegalArgumentException::class.java) { AudioLocation.parse("https://host/audio.wav") }
    }
}
