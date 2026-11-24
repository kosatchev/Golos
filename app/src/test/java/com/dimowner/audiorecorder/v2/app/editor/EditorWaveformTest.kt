package com.dimowner.audiorecorder.v2.app.editor

import android.media.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class EditorWaveformTest {
    @Test fun detailedPeaksUseAllChannelsAndOnlyTheRequestedTimeWindow() {
        // Four stereo frames at 1 kHz, beginning at 100 ms. Keep only frames 101 and 102.
        val pcm = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        listOf(32000, 0, 12, -1000, -32768, 3, 30000, 0).forEach { pcm.putShort(it.toShort()) }
        pcm.flip()
        val peaks = IntArray(2)
        collectPeaks(pcm, AudioFormat.ENCODING_PCM_16BIT, 2, 1000, 100000, 101, 103, peaks) {}
        assertArrayEquals(intArrayOf(1000, 32768), peaks)
    }

    @Test fun pcmFloatAndUnsignedEightBitAudioAreSupported() {
        val floats = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(-0.5f).putFloat(1f)
        floats.flip()
        val peaks = IntArray(2)
        collectPeaks(floats, AudioFormat.ENCODING_PCM_FLOAT, 1, 1000, 0, 0, 2, peaks) {}
        assertArrayEquals(intArrayOf(16383, 32767), peaks)
        val bytes = ByteBuffer.wrap(byteArrayOf(0, 128.toByte(), 255.toByte()))
        val bytePeaks = IntArray(3)
        collectPeaks(bytes, AudioFormat.ENCODING_PCM_8BIT, 1, 1000, 0, 0, 3, bytePeaks) {}
        assertArrayEquals(intArrayOf(32768, 0, 32512), bytePeaks)
    }

}
