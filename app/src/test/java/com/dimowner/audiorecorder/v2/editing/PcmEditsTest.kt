package com.dimowner.audiorecorder.v2.editing

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcmEditsTest {
    @get:Rule val temp = TemporaryFolder()
    private fun source(samples: ShortArray, channels: Int = 1): File = temp.newFile().apply {
        RandomAccessFile(this, "rw").use { out ->
            WaveFile.header(out, WaveFile.pcmFormat(1000, channels), samples.size * 2L)
            out.write(ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
                samples.forEach(::putShort)
            }.array())
        }
    }
    private fun samples(file: File): ShortArray {
        val info = WaveFile.inspect(file)!!
        return RandomAccessFile(file, "r").use { input ->
            input.seek(info.dataOffset)
            val pcm = ByteBuffer.wrap(ByteArray(info.dataBytes.toInt()).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
            ShortArray(pcm.remaining() / 2) { pcm.short }
        }
    }
    @Test fun deletingTheMiddleJoinsExactPcmFramesWithoutTouchingTheSource() {
        val raw = ShortArray(10) { (it * 1000).toShort() }
        val input = source(raw)
        val bytes = input.readBytes()
        val result = PcmEdits.render(input, temp.newFile(), listOf(AudioSegment(0, 3), AudioSegment(7, 10))) {}
        assertArrayEquals(shortArrayOf(0, 1000, 2000, 7000, 8000, 9000), samples(result.audio.file))
        assertEquals(6L, result.audio.duration)
        assertArrayEquals(bytes, input.readBytes())
    }
    @Test fun gainOnlyChangesSelectedStereoFramesAndReportsBothClippingPolarities() {
        val raw = shortArrayOf(1000, -1000, 20000, -20000, 3000, -3000)
        val input = source(raw, 2)
        val segments = listOf(AudioSegment(0, 1), AudioSegment(1, 2, 6.0206f), AudioSegment(2, 3))
        val result = PcmEdits.render(input, temp.newFile(), segments) {}
        assertArrayEquals(shortArrayOf(1000, -1000, 32767, -32768, 3000, -3000), samples(result.audio.file))
        assertEquals(2L, result.clippedSamples)
        assertEquals(result.clippedSamples, PcmEdits.render(input, null, segments) {}.clippedSamples)
        assertEquals(181, result.amplitudes.maxOrNull())
    }
    @Test fun attenuationAndCancellationUseTheSameStreamingPath() {
        val input = source(shortArrayOf(1000, -1000))
        val output = PcmEdits.render(input, temp.newFile(), listOf(AudioSegment(0, 2, -6.0206f))) {}
        assertArrayEquals(shortArrayOf(500, -500), samples(output.audio.file))
        assertThrows(InterruptedException::class.java) {
            PcmEdits.render(input, temp.newFile(), listOf(AudioSegment(0, 2))) { throw InterruptedException() }
        }
    }
    @Test fun extensiblePcmAndFloatingPointWavAreNormalizedBeforeProcessing() {
        for (floating in listOf(false, true)) {
            val input = temp.newFile()
            val format = if (floating) WaveFile.pcmFormat(1000, 1).apply {
                ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putShort(0, 3).putInt(8, 4000).putShort(12, 4).putShort(14, 32)
            } else WaveFile.pcmFormat(1000, 1).copyOf(40).apply {
                ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putShort(0, 65534.toShort()).putShort(16, 22).putShort(24, 1)
            }
            val data = if (floating) ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(0.5f).putFloat(-0.5f).array()
                else ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(1000).putShort(-1000).array()
            RandomAccessFile(input, "rw").use { WaveFile.header(it, format, data.size.toLong()); it.write(data) }
            val pcm = PcmEdits.pcm16(input, temp.newFile(), WaveFile.inspect(input)!!) {}
            val expected = if (floating) shortArrayOf(16384, -16383) else shortArrayOf(1000, -1000)
            assertArrayEquals(expected, samples(pcm))
            val result = PcmEdits.render(pcm, temp.newFile(), listOf(AudioSegment(0, 2))) {}
            assertArrayEquals(expected, samples(result.audio.file))
        }
    }
    @Test fun unsignedEightBitWavConvertsBeforeGain() {
        val input = temp.newFile()
        val format = WaveFile.pcmFormat(1000, 1).apply {
            ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(8, 1000).putShort(12, 1).putShort(14, 8)
        }
        RandomAccessFile(input, "rw").use { WaveFile.header(it, format, 4); it.write(byteArrayOf(0, 128.toByte(), 255.toByte(), 128.toByte())) }
        val pcm = PcmEdits.pcm16(input, temp.newFile(), WaveFile.inspect(input)!!) {}
        assertArrayEquals(shortArrayOf(-32768, 0, 32512, 0), samples(pcm))
    }
}
