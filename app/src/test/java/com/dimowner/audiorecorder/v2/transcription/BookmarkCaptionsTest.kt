package com.dimowner.audiorecorder.v2.transcription

import org.junit.Assert.*
import org.junit.Test

class BookmarkCaptionsTest {
    private val words = listOf(TranscriptWord("Первая", 100, 300), TranscriptWord("мысль.", 400, 700),
        TranscriptWord("Следующая", 3000, 3300), TranscriptWord("фраза", 3400, 3700))
    @Test fun extractsTheContainingSentenceAndStopsAtPunctuationAndPauses() {
        val index = BookmarkCaptionIndex(words)
        assertEquals("Первая мысль.", index.caption(250))
        assertEquals("Первая мысль.", index.caption(350))
        assertEquals("Следующая фраза", index.caption(3500))
        assertNull(index.caption(9000))
        assertNull(index.caption(-1))
    }
    @Test fun aZeroDurationWordAndUnicodeAreKeptWhole() {
        val index = BookmarkCaptionIndex(listOf(TranscriptWord("🙂", 50, 50), TranscriptWord("слово", 70, 90)))
        assertEquals("🙂 слово", index.caption(50))
        val bounded = BookmarkCaptionIndex(List(100) { TranscriptWord("длинноеслово$it", it * 100L, it * 100L + 50) }).caption(5000)!!
        assertTrue(bounded.length <= 200)
        assertTrue(bounded.contains("длинноеслово50"))
        assertFalse(bounded.endsWith("длинное"))
    }
    @Test fun nearestIntervalUsesAnEarlierLongWordWhenIntervalsOverlap() {
        val index = BookmarkCaptionIndex(listOf(TranscriptWord("долго.", 0, 10000), TranscriptWord("кратко.", 1000, 1100)))
        assertEquals("долго.", index.caption(8000))
    }
    @Test fun dividersUseBoundariesWithoutChangingWordsOrBookmarks() {
        val marks = listOf(AudioBookmark("start", 0), AudioBookmark("inside", 150), AudioBookmark("gap", 1500), AudioBookmark("end", 9000))
        val before = words.toList()
        val dividers = bookmarkDividers(words, marks)
        assertEquals(listOf("start", "inside"), dividers.getValue(0).map { it.id })
        assertEquals("gap", dividers.getValue(2).single().id)
        assertEquals("end", dividers.getValue(4).single().id)
        assertEquals(before, words)
        assertTrue(bookmarkDividers(emptyList(), marks).isEmpty())
    }
    @Test fun fillsOnlyBlankDescriptionsThenOffersTheWholeAvailableScope() {
        val marks = listOf(AudioBookmark("manual", 200, "моё описание"), AudioBookmark("blank", 3500, "  "), AudioBookmark("silence", 12000, "оставить"))
        val first = automaticBookmarkBatch(marks, BookmarkCaptionIndex(words), "version")
        assertEquals(setOf("blank"), first.comments.keys); assertEquals(0, first.overwriteCount)
        val second = automaticBookmarkBatch(first.applyTo(marks), BookmarkCaptionIndex(words), "version")
        assertEquals(setOf("manual", "blank"), second.comments.keys)
        assertEquals(2, second.overwriteCount)
        assertFalse(second.comments.containsKey("silence")); assertEquals(1, second.skipped)
        val selected = automaticBookmarkBatch(marks, BookmarkCaptionIndex(words), "version", setOf("manual"))
        assertEquals(setOf("manual"), selected.comments.keys)
    }
    @Test fun aWorkingTimelineUsesItsOwnWordTimesForTheSameStableIds() {
        val marks = listOf(AudioBookmark("after-cut", 20000, ""))
        val plan = automaticBookmarkBatch(marks, BookmarkCaptionIndex(words), "v", workingTimes = mapOf("after-cut" to 200L))
        assertEquals("Первая мысль.", plan.comments["after-cut"])
        assertEquals(20000L, plan.applyTo(marks).single().timeMs)
    }
    @Test fun patchPreservesConcurrentAdditionsAndRejectsEditedOrDeletedTargets() {
        val before = AudioBookmark("chosen", 100, "old")
        val other = AudioBookmark("new", 200, "added")
        val patch = BookmarkBatch(listOf(before), comments = mapOf("chosen" to "updated"))
        assertEquals(listOf(before.copy(comment = "updated"), other), patch.applyTo(listOf(before, other)))
        assertThrows(BookmarkChangedException::class.java) { patch.applyTo(listOf(before.copy(comment = "external"), other)) }
        assertThrows(BookmarkChangedException::class.java) { patch.applyTo(listOf(other)) }
        assertEquals(listOf(other), BookmarkBatch(listOf(before), deleteIds = setOf("chosen")).applyTo(listOf(before, other)))
    }
    @Test fun textRevisionIgnoresBookmarkChangesButDetectsAlignmentAndTextChanges() {
        val doc = TimedTranscript(text = "слово", sourceHash = "a".repeat(64), durationMs = 1000, engineId = "test", completedSamples = 16000,
            tokens = listOf(SpeechToken(1, "▁слово", 100, 300)))
        val version = bookmarkTextRevision(doc)
        assertEquals(version, bookmarkTextRevision(doc.copy(bookmarks = listOf(AudioBookmark("new", 200)))))
        assertNotEquals(version, bookmarkTextRevision(doc.copy(text = "исправлено")))
        assertNotEquals(version, bookmarkTextRevision(doc.copy(tokens = listOf(doc.tokens.single().copy(startMs = 110)))))
    }
}
