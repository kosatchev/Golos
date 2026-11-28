package com.dimowner.audiorecorder.v2.transcription

import com.dimowner.audiorecorder.v2.editing.*
import org.junit.Assert.*
import org.junit.Test

class TranscriptEditsTest {
    private val doc = TimedTranscript(text = "Один два три", sourceHash = "a".repeat(64), durationMs = 3000,
        engineId = "test", completedSamples = 48000,
        tokens = listOf(SpeechToken(1, "▁Один", 100, 700), SpeechToken(2, "▁два", 1200, 1800), SpeechToken(3, "▁три", 2200, 2800)),
        bookmarks = listOf(AudioBookmark("a", 100), AudioBookmark("b", 1500), AudioBookmark("c", 2500)))
    @Test fun trimCutsTokensAndBookmarksAtActualOutputBoundaries() {
        val output = doc.edited(listOf(AudioSegment(500, 2500)), "b".repeat(64), 2000)
        assertEquals(listOf(SpeechToken(1, "▁Один", 0, 200), SpeechToken(2, "▁два", 700, 1300), SpeechToken(3, "▁три", 1700, 2000)), output.tokens)
        assertEquals(listOf(AudioBookmark("b", 1000), AudioBookmark("c", 2000)), output.bookmarks)
        assertEquals("b".repeat(64), output.sourceHash)
        assertEquals(output, TimedTranscript.decode(output.encode()))
    }
    @Test fun deletingMiddleRemovesItsWordsAndShiftsSurvivors() {
        val output = doc.edited(listOf(AudioSegment(0, 1000), AudioSegment(2000, 3000)), "b".repeat(64), 2000)
        assertEquals("Один три", output.text)
        assertEquals(listOf(doc.tokens[0], doc.tokens[2].copy(startMs = 1200, endMs = 1800)), output.tokens)
        assertEquals(listOf(AudioBookmark("a", 100), AudioBookmark("c", 1500)), output.bookmarks)
    }
    @Test fun splitGivesBothPartsIndependentClippedTokenTimes() {
        val a = doc.edited(listOf(AudioSegment(0, 1500)), "b".repeat(64), 1500)
        val b = doc.edited(listOf(AudioSegment(1500, 3000)), "c".repeat(64), 1500)
        assertEquals(SpeechToken(2, "▁два", 1200, 1500), a.tokens.last())
        assertEquals(SpeechToken(2, "▁два", 0, 300), b.tokens.first())
        assertEquals("два три", b.text)
    }
    @Test fun compatibleMuteRetainsEveryTokenAndTime() {
        val timeline = listOf(AudioSegment(0, 3000)).level(500, 2000, LevelChange(mute = true, compatibleFrames = true))
        val output = doc.edited(timeline, "b".repeat(64), 3000)
        assertEquals(doc.tokens, output.tokens); assertEquals(doc.text, output.text); assertEquals(doc.bookmarks, output.bookmarks)
    }
    @Test fun crossfadeRetainsBothVoicesAndMergesSplitTokens() {
        val timeline = joinSegments(listOf(AudioSegment(0, 1500)), listOf(AudioSegment(2000, 3000)), JoinTransition(true, 100))
        val output = doc.edited(timeline, "b".repeat(64), timeline.timelineDuration)
        assertEquals(2400L, output.durationMs)
        assertEquals(1, output.tokens.count { it.id == 2 })
        assertEquals(1600L, output.tokens.last().startMs)
        output.validated()
    }
}
