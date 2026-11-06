package com.dimowner.audiorecorder.v2.editing

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioTransitionsTest {
    @get:Rule val temp = TemporaryFolder()
    private fun source(rate: Int, samples: ShortArray): File = temp.newFile().apply {
        RandomAccessFile(this, "rw").use { output ->
            WaveFile.header(output, WaveFile.pcmFormat(rate, 1), samples.size * 2L)
            output.write(ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { samples.forEach(::putShort) }.array())
        }
    }
    private fun render(file: File, segments: List<AudioSegment>): Pair<PcmEdits.Result, ShortArray> {
        val result = PcmEdits.render(file, temp.newFile(), segments) {}
        val info = WaveFile.inspect(result.audio.file)!!
        val samples = RandomAccessFile(result.audio.file, "r").use { input ->
            input.seek(info.dataOffset)
            val pcm = ByteBuffer.wrap(ByteArray(info.dataBytes.toInt()).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
            ShortArray(pcm.remaining() / 2) { pcm.short }
        }
        return result to samples
    }
    @Test fun oldSavedTimelinesRemainReadableWithoutEnvelopeOrMicrosecondFields() {
        val old = """[{"start":0,"end":3000,"gainDb":0.0}]"""
        assertEquals(listOf(AudioSegment(0, 3000)), AudioSegments.decode(old, 3000))
    }
    @Test fun muteKeepsDurationAndRampsOnlyInsideTheSelection() {
        val input = source(1000, ShortArray(1000) { 10000 })
        val segments = listOf(AudioSegment(0, 1000)).level(100, 200, LevelChange(mute = true))
        val (result, pcm) = render(input, segments)
        assertEquals(1000L, result.audio.duration)
        for ((index, value) in listOf(99 to 10000, 100 to 10000, 105 to 5000, 110 to 0,
            150 to 0, 190 to 0, 195 to 5000, 199 to 9000, 200 to 10000)) assertEquals("sample $index", value, pcm[index].toInt())
        assertEquals(0L, result.clippedSamples)
    }
    @Test fun aOneMillisecondMuteHasQuarterMillisecondEdgesAndHalfASelectionOfSilence() {
        val input = source(48000, ShortArray(144) { 12000 })
        val segments = listOf(AudioSegment(0, 3)).level(1, 2, LevelChange(mute = true))
        val (_, pcm) = render(input, segments)
        assertEquals(144, pcm.size)
        assertEquals(12000, pcm[48].toInt())
        assertEquals(6000, pcm[54].toInt())
        for (i in 60..84) assertEquals(0, pcm[i].toInt())
        assertEquals(6000, pcm[90].toInt())
        assertEquals(12000, pcm[96].toInt())
        assertEquals(0.25, effectiveTransition(10, 1.0), 0.0)
    }
    @Test fun gainTransitionReturnsToTheUnchangedSignalAtBothEdges() {
        val input = source(1000, ShortArray(100) { 10000 })
        val (_, pcm) = render(input, listOf(AudioSegment(0, 100)).level(20, 80, LevelChange(6.0206f)))
        assertEquals(10000, pcm[20].toInt())
        assertEquals(15000, pcm[25].toInt())
        assertEquals(20000, pcm[30].toInt())
        assertEquals(15000, pcm[75].toInt())
        assertEquals(10000, pcm[80].toInt())
    }
    @Test fun crossfadeMixesTheTwoSourcesAndShortensOnlyByTheOverlap() {
        val input = source(1000, ShortArray(3000) { if (it < 1000) 10000 else -10000 })
        val segments = joinSegments(listOf(AudioSegment(0, 1000)), listOf(AudioSegment(2000, 3000)), JoinTransition())
        val (result, pcm) = render(input, segments)
        assertEquals(1990L, segments.timelineDuration)
        assertEquals(1990L, result.audio.duration)
        assertEquals(10000, pcm[990].toInt())
        assertEquals(0, pcm[995].toInt())
        assertEquals(-8000, pcm[999].toInt())
        assertEquals(-10000, pcm[1000].toInt())
        assertEquals(segments, AudioSegments.decode(AudioSegments.encode(segments), 3000))
    }
    @Test fun submillisecondOverlapSurvivesSerializationAndSubsequentCropping() {
        val input = source(48000, ShortArray(144) { if (it < 48) 12000 else -12000 })
        val segments = joinSegments(listOf(AudioSegment(0, 1)), listOf(AudioSegment(2, 3)), JoinTransition())
        assertEquals(1750L, segments.timelineUs)
        val decoded = AudioSegments.decode(AudioSegments.encode(segments), 3)
        val (_, pcm) = render(input, decoded)
        assertEquals(84, pcm.size)
        assertEquals(12000, pcm[36].toInt())
        assertEquals(0, pcm[42].toInt())
        assertEquals(-12000, pcm[48].toInt())
        val (_, tail) = render(input, decoded.slice(1, decoded.timelineDuration))
        assertArrayEquals(pcm.copyOfRange(48, pcm.size), tail)
    }
    @Test fun edgeDeletionAndTrimmingUseIndependentFadesWithoutChangingLength() {
        val input = source(1000, ShortArray(100) { 10000 })
        val remaining = joinSegments(emptyList(), listOf(AudioSegment(50, 100)), JoinTransition())
        val (_, fadeIn) = render(input, remaining)
        assertEquals(0, fadeIn[0].toInt()); assertEquals(10000, fadeIn[10].toInt()); assertEquals(10000, fadeIn.last().toInt())
        val (_, fadeOut) = render(input, listOf(AudioSegment(20, 80)).fadeEdges(CutTransitions(false, true)))
        assertEquals(60, fadeOut.size); assertEquals(10000, fadeOut[0].toInt()); assertEquals(1000, fadeOut.last().toInt())
    }
    @Test fun crossfadingAlreadyEditedSourcesPreservesTheirGainsAndMuteCurves() {
        val input = source(1000, ShortArray(1000) { 10000 })
        val left = listOf(AudioSegment(0, 200, -6.0206f))
        val right = listOf(AudioSegment(600, 1000)).level(0, 400, LevelChange(mute = true, smooth = false))
        val (_, pcm) = render(input, joinSegments(left, right, JoinTransition()))
        assertEquals(5000, pcm[190].toInt()); assertEquals(2500, pcm[195].toInt()); assertEquals(0, pcm[200].toInt())
    }
}
