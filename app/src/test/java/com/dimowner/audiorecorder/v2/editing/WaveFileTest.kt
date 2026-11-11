package com.dimowner.audiorecorder.v2.editing

import com.dimowner.audiorecorder.v2.app.home.formatPlaybackPosition
import com.dimowner.audiorecorder.v2.app.home.parsePlaybackPosition
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException

class WaveFileTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun source(): Pair<File, ByteArray> {
        val samples = ByteArray(8000 * 2 * 3) { (it % 251).toByte() }
        val file = temporary.newFile("speech.wav")
        RandomAccessFile(file, "rw").use { WaveFile.header(it, WaveFile.pcmFormat(8000, 1), samples.size.toLong()); it.write(samples) }
        return file to samples
    }
    private fun data(file: File): ByteArray {
        val info = requireNotNull(WaveFile.inspect(file))
        return RandomAccessFile(file, "r").use { it.seek(info.dataOffset); ByteArray(info.dataBytes.toInt()).also(it::readFully) }
    }
    @Test fun splittingPreservesEveryPcmByteAndProducesValidFiles() {
        val (source, samples) = source()
        val first = temporary.newFolder("first"); val second = temporary.newFolder("second")
        val a = AudioFileEditor().cut(source, first, 0, 1234) {}
        val b = AudioFileEditor().cut(source, second, 1234, 3000) {}
        assertArrayEquals(samples, data(a.file) + data(b.file))
        assertEquals(1234L, a.duration); assertEquals(1766L, b.duration)
        assertArrayEquals(samples, data(source))
    }
    @Test fun trimmingRetainsOnlyTheSelectedFrames() {
        val (source, samples) = source()
        val result = AudioFileEditor().cut(source, temporary.newFolder(), 1000, 2500) {}
        assertArrayEquals(samples.copyOfRange(16000, 40000), data(result.file))
        assertEquals(1500L, result.duration)
    }
    @Test fun aNonemptyMillisecondClipCannotBecomeAnUnfinishedZeroDurationRecord() {
        val source = temporary.newFile("44100.wav")
        RandomAccessFile(source, "rw").use { output ->
            WaveFile.header(output, WaveFile.pcmFormat(44100, 1), 44100L * 2)
            output.write(ByteArray(44100 * 2))
        }
        val result = AudioFileEditor().cut(source, temporary.newFolder(), 0, 1) {}
        assertEquals(1L, result.duration)
        assertEquals(88L, WaveFile.inspect(result.file)!!.dataBytes)
    }
    @Test fun cancellationNeverChangesTheInput() {
        val (source, samples) = source()
        assertThrows(CancellationException::class.java) {
            AudioFileEditor().cut(source, temporary.newFolder(), 0, 1500) { throw CancellationException() }
        }
        assertArrayEquals(samples, data(source))
    }
    @Test fun cutBoundariesCannotCreateEmptyRecordings() {
        assertThrows(IllegalArgumentException::class.java) { editRanges(AudioEditAction.SPLIT, 0, 3000) }
        assertThrows(IllegalArgumentException::class.java) { editRanges(AudioEditAction.DELETE_BEFORE, 3000, 3000) }
        assertEquals(listOf(AudioRange(1000, 3000)), editRanges(AudioEditAction.DELETE_BEFORE, 1000, 3000))
        assertEquals(listOf(AudioRange(0, 1000)), editRanges(AudioEditAction.DELETE_AFTER, 1000, 3000))
    }
    @Test fun timerRoundTripsMillisecondsEvenInLongRecordings() {
        for (value in listOf(0L, 1L, 123456L, 3_600_001L, 43_200_123L)) {
            assertEquals(value, parsePlaybackPosition(formatPlaybackPosition(value), 50_000_000L))
        }
        assertEquals("01:23.456", formatPlaybackPosition(83456))
        assertEquals(83450L, parsePlaybackPosition("01:23.45", 100000))
        assertEquals(83456L, parsePlaybackPosition("01:23,456", 100000))
    }
    @Test fun timerRejectsOverflowAndPositionsOutsideTheRecording() {
        for (text in listOf("99:00.000", "00:60.000", "-1:02", "1.5", "1:02.1234", "999999999999999999999:00:00.000")) {
            assertNull(text, parsePlaybackPosition(text, 180000))
        }
    }
}
