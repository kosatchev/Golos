package com.dimowner.audiorecorder.v2.transcription

import com.dimowner.audiorecorder.v2.editing.*
import com.dimowner.audiorecorder.v2.app.components.bookmarkMarkers
import org.junit.Assert.*
import org.junit.Test

class AudioBookmarkTest {
    private fun doc(bookmarks: List<AudioBookmark>) = TimedTranscript(text = "", sourceHash = "a".repeat(64),
        durationMs = 3000, engineId = "", completedSamples = 0, tokens = emptyList(), bookmarks = bookmarks)
    @Test fun versionTwoRoundTripsAndVersionOneWithoutBookmarksRemainsReadable() {
        val b = AudioBookmark("uuid", 1234, "Кириллица и emoji 🙂")
        assertEquals(doc(listOf(b)), TimedTranscript.decode(doc(listOf(b)).encode()))
        val legacy = com.google.gson.JsonParser.parseString(doc(emptyList()).copy(version = 1).encode()).asJsonObject
        legacy.remove("bookmarks")
        assertTrue(TimedTranscript.decode(legacy.toString()).bookmarks.isEmpty())
        assertEquals(1, TimedTranscript.decode(legacy.toString()).version)
        assertTrue(doc(listOf(b)).metadataJson().contains("\"bookmarks\":[]"))
    }
    @Test fun rejectsDuplicateIdentityOutOfRangeTimesAndOversizedComments() {
        val mark = AudioBookmark("a", 100)
        for (marks in listOf(listOf(mark, mark), listOf(mark.copy(timeMs = -1)), listOf(mark.copy(timeMs = 3001)),
            listOf(mark.copy(id = "")), listOf(mark.copy(comment = "x".repeat(4001))))) {
            assertThrows(IllegalArgumentException::class.java) { doc(marks).validated() }
        }
    }
    @Test fun aDraftDeletionHidesInteriorMarkersShiftsLaterOnesAndUndoRestoresThem() {
        val source = listOf(AudioBookmark("a", 100), AudioBookmark("b", 1200), AudioBookmark("c", 2500), AudioBookmark("end", 3000))
        val cut = listOf(AudioSegment(0, 500), AudioSegment(2000, 3000))
        assertEquals(listOf(AudioBookmark("a", 100), AudioBookmark("c", 1000), AudioBookmark("end", 1500)), source.onTimeline(cut))
        assertEquals(source, source.onTimeline(listOf(AudioSegment(0, 3000))))
    }
    @Test fun gainBoundariesAndCrossfadeVoicesDoNotDuplicateBookmarkIds() {
        val source = listOf(AudioBookmark("a", 950), AudioBookmark("b", 2050))
        val joined = joinSegments(listOf(AudioSegment(0, 1000)), listOf(AudioSegment(2000, 3000)), JoinTransition(true, 100))
        assertEquals(listOf(AudioBookmark("a", 950), AudioBookmark("b", 950)), source.onTimeline(joined))
        assertEquals(listOf(AudioBookmark("a", 950)), source.onTimeline(listOf(AudioSegment(0, 950), AudioSegment(950, 1000, gainDb = 6f))))
    }
    @Test fun visibleMarkersExposeIdsAndNearbyMarkersFormOneCluster() {
        val source = listOf(AudioBookmark("a", 0), AudioBookmark("b", 1000), AudioBookmark("c", 1010), AudioBookmark("d", 2000))
        val markers = bookmarkMarkers(source, 1500.0, 1200.0, 360f, 42f)
        assertEquals(2, markers.size)
        assertEquals("2–3", markers[0].label); assertNull(markers[0].bookmark)
        assertEquals(listOf("b", "c"), markers[0].bookmarks.map { it.id })
        assertEquals("4", markers[1].label); assertEquals("d", markers[1].bookmark!!.id)
        assertTrue(bookmarkMarkers(source, 0.0, 100.0, 0f, 42f).isEmpty())
    }
    @Test fun bookmarksAtFractionalDraftEdgesStayAtTheRequestedStartAndEnd() {
        for ((from, until) in listOf(100L to 3900L, 900L to 5100L)) {
            val segments = listOf(AudioSegment(0, 6, sourceStartUs = from, sourceEndUs = until))
            for (at in listOf(0L, segments.timelineDuration)) {
                val source = AudioBookmark("edge-$at", bookmarkSourceTime(segments, at))
                assertEquals(at, listOf(source).onTimeline(segments).single().timeMs)
            }
        }
    }

    @Test fun workingBatchMapsOnlyTheChosenIdsAndRejectsAmbiguousNewPositions() {
        val source = listOf(AudioBookmark("a", 2200, "comment"), AudioBookmark("b", 2600, "other"))
        val segments = listOf(AudioSegment(2000, 3000))
        val working = source.onTimeline(segments)
        val batch = BookmarkBatch(working.take(1), times = mapOf("a" to 400L), comments = mapOf("a" to "new"))
        val result = batch.toSourceBookmarks(source, segments).applyTo(source)
        assertEquals(listOf(source[0].copy(timeMs = 2400, comment = "new"), source[1]), result)
        val overlap = joinSegments(listOf(AudioSegment(0, 1000)), listOf(AudioSegment(2000, 3000)), JoinTransition(true, 100))
        assertThrows(BookmarkAmbiguousException::class.java) { uniqueBookmarkSourceTime(overlap, 950) }
        assertEquals(2200L, uniqueBookmarkSourceTime(segments, 200))
    }

    @Test fun aRepeatedSourcePointCannotSilentlyJumpToItsEarlierWorkingOccurrence() {
        val repeated = listOf(AudioSegment(0, 1000), AudioSegment(0, 1000))
        assertEquals(500L, uniqueBookmarkSourceTime(repeated, 500))
        assertThrows(BookmarkAmbiguousException::class.java) { uniqueBookmarkSourceTime(repeated, 1500) }
    }

}
