package com.dimowner.audiorecorder.v2.editing

import org.junit.Assert.*
import org.junit.Test

class PacketTimelineTest {
    @Test fun muteExpandsToEveryIntersectingFrameWithoutChangingLength() {
        val segments = listOf(AudioSegment(0, 100)).level(25, 45, LevelChange(mute = true, compatibleFrames = true))
        assertTrue(segments.canCopyPackets); assertTrue(segments.hasPacketMute); assertTrue(segments.needsPcm)
        val plan = PacketTimeline(segments)
        assertFalse(plan.muted(0, 20_000)); assertTrue(plan.muted(20_000, 40_000))
        assertTrue(plan.muted(40_000, 60_000)); assertFalse(plan.muted(60_000, 80_000))
        repeat(5) { plan.append(it * 20_000L, (it + 1) * 20_000L) }
        assertEquals(100_000L, plan.durationUs); assertEquals(1, plan.mapping.size)
        assertEquals(100L, plan.mapping.timelineDuration)
    }
    @Test fun removedFramesUseTheActualRetainedTimelineForAllMetadata() {
        val plan = PacketTimeline(listOf(AudioSegment(25, 45), AudioSegment(80, 100)))
        assertFalse(plan.includes(20_000)); assertTrue(plan.includes(40_000)); assertTrue(plan.includes(80_000))
        plan.append(40_000, 60_000); plan.append(80_000, 100_000)
        assertEquals(40_000L, plan.durationUs); assertEquals(listOf(40L, 80L), plan.mapping.map { it.start })
    }
    @Test fun compatibleMuteDisablesSmoothingAndCannotBeAppliedOverMixedOrAmplifiedAudio() {
        val original = listOf(AudioSegment(0, 100))
        val options = LevelChange(mute = true, smooth = true, compatibleFrames = true)
        val muted = original.level(20, 60, options)
        assertTrue(muted.all { it.envelopes.isNullOrEmpty() }); assertEquals(0f, muted[1].displayGain(0.0))
        assertEquals(0.0, muted[1].voices().single().envelopes!!.last().at(0.0), 0.0)
        assertThrows(IllegalArgumentException::class.java) { original.amplify(0, 100, 6f).level(20, 60, options) }
        val restored = AudioSegments.decode(AudioSegments.encode(muted), 100)
        assertEquals(muted, restored)
        assertTrue(restored.slice(10, 90).hasPacketMute)
    }
    @Test fun savedWaveformProjectsRemovedAndMutedPackets() {
        val result = PacketEditResult(EditedAudio(java.io.File("unused"), 100, 1000, 1, 16000),
            listOf(AudioSegment(0, 100)), listOf(20_000L until 60_000L))
        assertArrayEquals(intArrayOf(2, 0, 0, 2, 2), result.amplitudes(intArrayOf(2, 2, 2, 2, 2), 100))
        val joined = result.copy(audio = result.audio.copy(duration = 40), mapping = listOf(AudioSegment(20, 40), AudioSegment(80, 100)), mutedRanges = emptyList())
        assertArrayEquals(intArrayOf(20, 80), joined.amplitudes(intArrayOf(0, 20, 40, 60, 80), 100))
    }

}
