package com.dimowner.audiorecorder.v2.editing

import android.media.MediaFormat
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class AudioEncodingFormatTest {
    private fun aac(bytes: ByteArray) = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 44100, 2).apply { setByteBuffer("csd-0", ByteBuffer.wrap(bytes)) }
    @Test fun ordinaryLcHasACompatibleSilenceProfile() {
        val format = aac(byteArrayOf(0x12, 0x10))
        assertNotNull(AudioEncoding.aacConfig(format))
        assertTrue(AudioEncoding.profile(format, "m4a")!!.packetSilence)
        assertEquals("aac", AudioEncoding.profile(format, "aac")!!.extension)
    }
    @Test fun explicitSbrAbsentExtensionStillUsesOrdinaryLcSilence() {
        val format = aac(byteArrayOf(0x12, 0x10, 0x56, 0xe5.toByte(), 0))
        assertArrayEquals(byteArrayOf(0x12, 0x10), AudioEncoding.aacConfig(format))
    }
    @Test fun differentProfileOrFrameLengthCannotPretendToBeCompatible() {
        assertNull(AudioEncoding.aacConfig(aac(byteArrayOf(0x2a, 0x10))))
        assertNull(AudioEncoding.aacConfig(aac(byteArrayOf(0x12, 0x14))))
        val wrongRate = aac(byteArrayOf(0x11, 0x90.toByte()))
        assertNull(AudioEncoding.aacConfig(wrongRate))
    }
    @Test fun unsupportedMp3EncodingNeverOffersASubstituteAsOriginal() {
        val mp3 = MediaFormat.createAudioFormat("audio/mpeg", 44100, 2)
        assertNull(AudioEncoding.profile(mp3, "mp3"))
    }
}
