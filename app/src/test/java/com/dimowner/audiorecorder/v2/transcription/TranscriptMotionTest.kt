package com.dimowner.audiorecorder.v2.transcription

import org.junit.Assert.*
import org.junit.Test

class TranscriptMotionTest {
    private val words = listOf(TranscriptWord("long", 0, 1000), TranscriptWord("fast", 1000, 1100),
        TranscriptWord("after pause", 4000, 6000))
    private fun scale() = TranscriptMotion(words, doubleArrayOf(120.0, 40.0, 220.0), 7000, 12.0)

    @Test fun longPausesHaveSeparateCellsAndKeepTheOriginalWordIndices() {
        val source = listOf(TranscriptWord("one", 1500, 1800), TranscriptWord("two", 2200, 2500),
            TranscriptWord("three", 10000, 10500))
        val track = transcriptTrackItems(source, 13000)
        assertEquals(listOf(null, 0, 1, null, 2, null), track.map { it.wordIndex })
        assertEquals(0L to 1500L, track.first().word.let { it.startMs to it.endMs })
        assertEquals(2500L to 10000L, track[3].word.let { it.startMs to it.endMs })
        assertEquals(10500L to 13000L, track.last().word.let { it.startMs to it.endMs })
        val scale = TranscriptMotion(track.map { it.word }, DoubleArray(track.size) { 100.0 }, 13000, 12.0)
        val item = wordAt(track.map { it.word }, 7000)
        assertTrue(track[item].isPause)
        val viewport = TranscriptReadingViewport(100.0, scale.totalWidth)
        assertEquals(scale.wordCenter(item), viewport.follow(scale.wordCenter(item), 300.0, pause = true), 0.0)
        for (time in listOf(0.0, 1200.0, 3000.0, 7000.0, 9900.0, 12900.0))
            assertEquals(time, scale.timeAt(scale.offsetAt(time)), 0.00001)
    }
    @Test fun shortBreathingPausesDoNotBreakTheWordGroups() {
        val source = listOf(TranscriptWord("one", 0, 500), TranscriptWord("two", 900, 1300))
        assertEquals(listOf(0, 1), transcriptTrackItems(source, 1500).map { it.wordIndex })
    }
    @Test fun overlappingWordsDoNotInsertFalsePausesAndVeryLongSilenceHasBoundedWidth() {
        val source = listOf(TranscriptWord("one", 0, 5000), TranscriptWord("two", 100, 200),
            TranscriptWord("three", 1500, 1800))
        val track = transcriptTrackItems(source, 300000)
        assertEquals(listOf(0, 1, 2, null), track.map { it.wordIndex })
        assertEquals(5000L, track.last().word.startMs)
        assertEquals(240.0, track.last().pauseWidthDp, 0.0)
    }

    @Test fun motionAdvancesWithinWordsAndAcrossTheirBoundaries() {
        val scale = scale()
        assertTrue(scale.offsetAt(200.0) < scale.offsetAt(400.0))
        assertTrue(scale.offsetAt(400.0) < scale.offsetAt(800.0))
        assertTrue(scale.offsetAt(1010.0) < scale.offsetAt(1050.0))
        assertTrue(scale.offsetAt(2000.0) < scale.offsetAt(3000.0))
        var before = scale.offsetAt(0.0)
        for (t in 1..7000) {
            val next = scale.offsetAt(t.toDouble())
            assertTrue("backwards at $t", next >= before)
            assertTrue(next.isFinite())
            before = next
        }
    }

    @Test fun velocityIsContinuousAtWordEdgesAndSilence() {
        val scale = scale()
        for (time in listOf(1000.0, 1100.0, 4000.0, 6000.0)) {
            val step = 0.0001
            val left = (scale.offsetAt(time) - scale.offsetAt(time - step)) / step
            val right = (scale.offsetAt(time + step) - scale.offsetAt(time)) / step
            assertEquals("velocity at $time", left, right, 0.0001)
        }
    }

    @Test fun draggingUsesTheInverseOfThePlaybackScale() {
        val scale = scale()
        for (t in 0..7000 step 7) {
            assertEquals(t.toDouble(), scale.timeAt(scale.offsetAt(t.toDouble())), 0.00001)
        }
        val a = scale.offsetAt(1000.0)
        val b = scale.offsetAt(1100.0)
        // The same pixel distance can cover very different audio durations.
        assertTrue(scale.timeAt(b + 5) - 1100 > scale.timeAt(a + 5) - 1000)
    }

    @Test fun leadingAndTrailingSilenceRemainReachable() {
        val scale = TranscriptMotion(listOf(TranscriptWord("word", 2000, 2500)), doubleArrayOf(160.0), 6000, 12.0)
        assertEquals(0.0, scale.timeAt(scale.offsetAt(0.0)), 0.0)
        assertEquals(1000.0, scale.timeAt(scale.offsetAt(1000.0)), 0.00001)
        assertEquals(4500.0, scale.timeAt(scale.offsetAt(4500.0)), 0.00001)
        assertEquals(6000.0, scale.timeAt(scale.offsetAt(6000.0)), 0.0)
        assertEquals(0.0, scale.timeAt(-100.0), 0.0)
        assertEquals(6000.0, scale.timeAt(10000.0), 0.0)
    }

    @Test fun draggingOutOfLongSilenceHasFiniteSmoothVelocity() {
        val scale = TranscriptMotion(listOf(TranscriptWord("word", 3000, 3100)), doubleArrayOf(160.0), 6000, 12.0)
        val step = 0.0001
        val first = scale.timeAt(step) - scale.timeAt(0.0)
        val next = scale.timeAt(2 * step) - scale.timeAt(step)
        assertTrue(first.isFinite() && first > 0)
        assertTrue(next / first > 0.9 && next / first < 1.1)
    }

    @Test fun duplicateTimesAndOverlappingWordsDoNotReverseTheScale() {
        val scale = TranscriptMotion(listOf(TranscriptWord("a", 0, 200), TranscriptWord("b", 100, 200),
            TranscriptWord("c", 200, 200)), doubleArrayOf(50.0, 30.0, 90.0), 500, 12.0)
        var previous = scale.offsetAt(0.0)
        for (t in 1..500) {
            val x = scale.offsetAt(t.toDouble())
            assertTrue(x >= previous)
            assertEquals(t.toDouble(), scale.timeAt(x), 0.00001)
            previous = x
        }
    }

    @Test fun subpixelMovementDoesNotGetQuantizedToWholePixels() {
        val scale = scale()
        val a = scale.scrollPosition(150.25)
        assertEquals(1, a.index)
        assertEquals(30, a.offset)
        assertEquals(0.25f, a.fraction)
        val b = scale.scrollPosition(150.5)
        assertEquals(a.offset, b.offset)
        assertEquals(0.5f, b.fraction)
    }

    @Test fun routinePlayerCallbacksDoNotJumpTheVisualClock() {
        val clock = TranscriptPlaybackClock()
        clock.update(1000, true, 1f, 0)
        val before = clock.positionAt(100)
        clock.update(1090, true, 1f, 100)
        assertEquals(before, clock.positionAt(100), 0.0)
        assertEquals(1290.0, clock.positionAt(300), 0.00001)
    }

    @Test fun callbackCorrectionsDoNotRunBackwardsAtSlowPlaybackSpeed() {
        val clock = TranscriptPlaybackClock()
        clock.update(1000, true, 0.5f, 0)
        clock.update(1000, true, 0.5f, 200)
        var previous = clock.positionAt(200)
        for (now in 201L..1000L) {
            val position = clock.positionAt(now)
            assertTrue(position >= previous)
            previous = position
        }
    }

    @Test fun loopAndLargeSeekSnapToTheActualPlayerPosition() {
        val clock = TranscriptPlaybackClock()
        clock.update(5000, true, 1f, 0)
        clock.update(1000, true, 1f, 100)
        assertEquals(1000.0, clock.positionAt(100), 0.0)
        clock.update(9000, true, 1f, 200)
        assertEquals(9000.0, clock.positionAt(200), 0.0)
        clock.update(9100, false, 1f, 300)
        assertEquals(9100.0, clock.positionAt(1000), 0.0)
    }

    @Test fun shortABLoopResetsEvenIfCallbacksMissedTheBackwardBoundary() {
        val clock = TranscriptPlaybackClock()
        clock.update(1100, true, 1f, 0, loopEndMs = 1200)
        assertTrue(clock.positionAt(250) > 1200)
        // Several short loops may happen between callbacks, so the next reported
        // position can be higher than the preceding report while still following a wrap.
        clock.update(1150, true, 1f, 250, loopEndMs = 1200)
        assertEquals(1150.0, clock.positionAt(250), 0.0)
    }

    @Test fun playbackRateChangesTheClockRate() {
        val clock = TranscriptPlaybackClock()
        clock.update(1000, true, 2f, 0)
        assertEquals(2000.0, clock.positionAt(500), 0.0)
        clock.update(2000, true, 0.5f, 500)
        assertEquals(2250.0, clock.positionAt(1000), 0.0)
    }
    @Test fun readingViewportHoldsNearbyWordsAndGroupsShortWords() {
        val viewport = TranscriptReadingViewport(40.0, 3000.0)
        assertEquals(40.0, viewport.follow(40.0, 300.0), 0.0)
        assertEquals(40.0, viewport.follow(85.0, 300.0), 0.0)
        assertEquals(170.0, viewport.follow(120.0, 300.0), 0.0)
        assertEquals(170.0, viewport.follow(200.0, 300.0), 0.0)
        assertEquals(330.0, viewport.follow(280.0, 300.0), 0.0)
    }

    @Test fun silenceDoesNotMoveTheReadingViewportAndResetSupportsSeeksAndLoops() {
        val viewport = TranscriptReadingViewport(500.0, 1000.0)
        assertEquals(500.0, viewport.follow(null, 300.0), 0.0)
        viewport.reset(100.0)
        assertEquals(100.0, viewport.follow(120.0, 300.0), 0.0)
        viewport.reset(900.0)
        assertEquals(350.0, viewport.follow(400.0, 300.0), 0.0)
    }

    @Test fun readingZoneUsesTheActualViewportWidthAndClampsAtContentEdges() {
        val narrow = TranscriptReadingViewport(100.0, 1000.0)
        val wide = TranscriptReadingViewport(100.0, 1000.0)
        assertEquals(250.0, narrow.follow(200.0, 300.0), 0.0)
        assertEquals(100.0, wide.follow(200.0, 900.0), 0.0)
        assertEquals(1000.0, narrow.follow(990.0, 300.0), 0.0)
        assertEquals(0.0, narrow.follow(10.0, 300.0), 0.0)
    }

}
