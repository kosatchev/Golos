package com.dimowner.audiorecorder.v2.app.components

import com.dimowner.audiorecorder.v2.transcription.AudioBookmark
import org.junit.Assert.*
import org.junit.Test

class MarkerGeometryTest {
    @Test fun handlesLeaveTheMiddleOfTheWaveformForScrubbing() {
        val mark = BookmarkMarker(150f, listOf(AudioBookmark("flag", 100)))
        val handles = markerHandles(listOf(mark), 400f, 200f, 1f, 150f, 250f)
        assertEquals(MarkerKind.BOOKMARK, markerAt(handles, 155f, 35f)?.kind)
        assertNull(markerAt(handles, 150f, 100f))
        assertEquals(MarkerKind.START, markerAt(handles, 140f, 185f)?.kind)
        assertEquals(MarkerKind.END, markerAt(handles, 260f, 185f)?.kind)
        assertNull(markerAt(handles, 350f, 40f))
    }
    @Test fun theActualGlyphBeatsAnotherHandlesPaddingAndClampsAtTheEdge() {
        val handles = markerHandles(emptyList(), 400f, 200f, 1f, 390f, 395f)
        assertEquals(MarkerKind.START, markerAt(handles, 368f, 180f)?.kind)
        assertEquals(MarkerKind.END, markerAt(handles, 398f, 180f)?.kind)
        assertTrue(handles.all { it.rect.left >= 0 && it.rect.right <= 400 })
    }
    @Test fun clustersDoNotJoinAnUnlimitedChainAndExposeEveryIdentity() {
        val marks = (0..999).map { AudioBookmark("id-$it", it * 10L) }
        val groups = bookmarkMarkers(marks, 5000.0, 10000.0, 1000f, 42f)
        assertTrue(groups.size > 20)
        assertEquals(marks.map { it.id }.toSet(), groups.flatMap { it.bookmarks }.map { it.id }.toSet())
        assertTrue(groups.all { (it.bookmarks.last().timeMs - it.bookmarks.first().timeMs) < 420 })
        val focused = bookmarkMarkers(marks, 5000.0, 10000.0, 1000f, 42f, focusedId = "id-500")
        assertEquals("id-500", focused.last().bookmark?.id)
    }
    @Test fun snapHasHysteresisAndBoundsTimeJumpsAtOverviewZoom() {
        val snap = BookmarkSnap(1000, 10.0, 1f)
        assertEquals(1000L, snap.at(1110.0)); assertTrue(snap.snapped)
        assertEquals(1000L, snap.at(1180.0))
        assertEquals(1210L, snap.at(1210.0)); assertFalse(snap.snapped)
        assertEquals(1180L, snap.at(1180.0))
        val overview = BookmarkSnap(1000, 1000.0, 1f)
        assertEquals(1600L, overview.at(1600.0))
        assertEquals(1000L, overview.at(1400.0))
        assertEquals(1900L, overview.at(1900.0))
    }
    @Test fun stableColorsDoNotDependOnOrderingOrTime() {
        val id = "bookmark-stable"
        val color = bookmarkColorKey(id)
        assertTrue(color in 0..5)
        assertEquals(color, bookmarkColorKey(AudioBookmark(id, 900, "new").id))
    }
    @Test fun bothABTagsRemainReachableAtEitherEdgeEvenWhenTheirTimesAlmostCoincide() {
        for ((a, b) in listOf(0f to 1f, 399f to 400f)) {
            val handles = markerHandles(emptyList(), 400f, 200f, 1f, a, b)
            val first = handles.first { it.kind == MarkerKind.START }
            val last = handles.first { it.kind == MarkerKind.END }
            assertTrue(first.rect.right <= last.rect.left || first.rect.bottom <= last.rect.top || last.rect.bottom <= first.rect.top)
            assertEquals(MarkerKind.START, markerAt(handles, (first.rect.left + first.rect.right) / 2, (first.rect.top + first.rect.bottom) / 2)?.kind)
            assertEquals(MarkerKind.END, markerAt(handles, (last.rect.left + last.rect.right) / 2, (last.rect.top + last.rect.bottom) / 2)?.kind)
        }
    }

}
