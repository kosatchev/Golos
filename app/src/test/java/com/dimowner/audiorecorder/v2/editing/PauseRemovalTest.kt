package com.dimowner.audiorecorder.v2.editing

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PauseRemovalTest {
    @get:Rule val temp = TemporaryFolder()
    private fun wave(frames: Int, channels: Int = 1, sample: (Int, Int) -> Short): File = temp.newFile().apply {
        RandomAccessFile(this, "rw").use { output ->
            WaveFile.header(output, WaveFile.pcmFormat(1000, channels), frames * channels * 2L)
            val bytes = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
            repeat(frames) { frame -> repeat(channels) { channel -> bytes.putShort(sample(frame, channel)) } }
            output.write(bytes.array())
        }
    }
    @Test fun onlyLongQuietRunsAreCutAndBothEdgesKeepPadding() {
        val file = wave(5000) { frame, _ -> if (frame in 500 until 2500 || frame in 3000 until 3999) 0 else 1000 }
        assertEquals(listOf(PauseRange(625, 2375)), PauseRemoval.detect(file))
    }
    @Test fun eitherStereoChannelAndNegativeFullScalePreventSilenceDetection() {
        val file = wave(4000, 2) { frame, channel -> if (frame < 2000 && channel == 1) Short.MIN_VALUE else 0 }
        assertEquals(listOf(PauseRange(2125, 3875)), PauseRemoval.detect(file))
    }
    @Test fun overlappingWordsAreProtectedIncludingTheirMargins() {
        val cuts = PauseRemoval.protect(listOf(PauseRange(100, 2900)),
            listOf(PauseRange(1000, 1500), PauseRange(1400, 2000)))
        assertEquals(listOf(PauseRange(100, 970), PauseRange(2030, 2900)), cuts)
        assertEquals(1260L, PauseRemoval.positionAfter(3000, cuts))
    }
    @Test fun silenceAnalysisPropagatesCancellation() {
        val file = wave(4000) { _, _ -> 0 }
        assertThrows(InterruptedException::class.java) { PauseRemoval.detect(file) { throw InterruptedException() } }
    }
    @Test fun peakAnalysisSeesUnclampedValuesSoAutoCanRemoveExistingClipping() {
        val file = wave(10) { _, _ -> 20000 }
        val result = PcmEdits.render(file, null, listOf(AudioSegment(0, 10, 6.0206f))) {}
        assertEquals(40000.0, result.peakAbsolute, .1)
        assertEquals(10L, result.clippedSamples)
    }
}
