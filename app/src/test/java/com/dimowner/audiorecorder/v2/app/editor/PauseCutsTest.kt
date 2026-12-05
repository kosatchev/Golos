package com.dimowner.audiorecorder.v2.app.editor

import com.dimowner.audiorecorder.v2.editing.*
import com.dimowner.audiorecorder.v2.transcription.*
import org.junit.Assert.*
import org.junit.Test

class PauseCutsTest {
    @Test fun selectionBoundsLimitCutsAndUnselectedAudioRemainsUnchanged() {
        val before = EditorDraft(EditorSelection(6000, 1000, 5000))
        val after = before.cutPauses(listOf(PauseRange(1500, 2500), PauseRange(3500, 4500)))
        assertEquals(listOf(AudioSegment(0, 1500), AudioSegment(2500, 3500), AudioSegment(4500, 6000)), after.segments)
        assertEquals(EditorSelection(4000, 1000, 3000), after.selection)
        assertThrows(IllegalArgumentException::class.java) { before.cutPauses(listOf(PauseRange(0, 500))) }
        assertThrows(IllegalArgumentException::class.java) { before.cutPauses(listOf(PauseRange(4900, 5100))) }
        assertEquals(EditorSelection(6000, 1000, 5000), before.selection)
    }
    @Test fun noMarkersMeansWholeTimelineAndOneMarkerUsesTheOpenEdge() {
        val all = EditorDraft(EditorSelection(6000)).cutPauses(listOf(PauseRange(125, 5875)))
        assertEquals(EditorSelection(250), all.selection)
        val first = EditorDraft(EditorSelection(6000, a = 2000))
        assertEquals(EditorSelection(5000, a = 2000), first.cutPauses(listOf(PauseRange(3000, 4000))).selection)
        val last = EditorDraft(EditorSelection(6000, b = 4000))
        assertEquals(EditorSelection(5000, b = 3000), last.cutPauses(listOf(PauseRange(1000, 2000))).selection)
    }
    @Test fun previousCutsGainWordsAndBookmarksSurvivePauseRemovalTogether() {
        val segments = listOf(AudioSegment(0, 2000, 6f), AudioSegment(4000, 10000))
        val draft = EditorDraft(EditorSelection(8000, 1000, 7000), originalDuration = 10000, sourceEnd = 10000, segments = segments)
        val doc = TimedTranscript(text = "тихо дальше", sourceHash = "a".repeat(64), durationMs = 10000,
            engineId = "test", completedSamples = 160000,
            tokens = listOf(SpeechToken(1, "▁тихо", 4500, 5000), SpeechToken(2, "▁дальше", 8000, 8500)),
            bookmarks = listOf(AudioBookmark("word", 4500), AudioBookmark("later", 8500)))
        val words = SearchableTranscript(doc.text, doc.words()).onTimeline(segments).timedWords
        val protected = PauseRemoval.protect(listOf(PauseRange(1125, 5875)), words.map { PauseRange(it.startMs, it.endMs) })
        val after = draft.cutPauses(protected)
        val output = doc.edited(after.segments, "b".repeat(64), after.selection.duration)
        assertEquals(listOf("тихо", "дальше"), output.words().map { it.text })
        assertEquals(doc.tokens.map { it.endMs - it.startMs }, output.tokens.map { it.endMs - it.startMs })
        assertEquals(PauseRemoval.positionAfter(2500, protected), output.tokens.first().startMs)
        assertEquals(PauseRemoval.positionAfter(6500, protected), output.bookmarks.last().timeMs)
        assertEquals(6f, after.segments.first().gainDb)
        assertEquals(1000L, after.selection.a)
        assertEquals(listOf(AudioSegment(0, 2000, 6f), AudioSegment(4000, 10000)), draft.segments)
        output.validated()
    }
}
