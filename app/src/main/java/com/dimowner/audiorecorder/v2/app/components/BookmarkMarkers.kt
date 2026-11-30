package com.dimowner.audiorecorder.v2.app.components

import com.dimowner.audiorecorder.v2.transcription.AudioBookmark
import com.dimowner.audiorecorder.v2.transcription.numberedOrder

internal data class BookmarkMarker(val x: Float, val bookmarks: List<AudioBookmark>, val label: String = "") {
    val bookmark get() = bookmarks.singleOrNull()
}

/** Bound the whole group, rather than joining an unlimited chain of close neighbours. */
internal fun bookmarkMarkers(bookmarks: List<AudioBookmark>, position: Double, span: Double,
    width: Float, gap: Float, sorted: Boolean = false, focusedId: String? = null): List<BookmarkMarker> {
    if (span <= 0 || width <= 0 || gap <= 0) return emptyList()
    val ordered = if (sorted) bookmarks else bookmarks.numberedOrder()
    val left = position - span / 2
    var lo = 0; var hi = ordered.size
    while (lo < hi) { val mid = (lo + hi) ushr 1; if (ordered[mid].timeMs < left) lo = mid + 1 else hi = mid }
    val result = mutableListOf<BookmarkMarker>()
    var group = mutableListOf<AudioBookmark>(); var firstX = 0f; var lastX = 0f
    var firstNumber = 0; var lastNumber = 0
    var focused: BookmarkMarker? = null
    fun flush() { if (group.isNotEmpty()) { result += BookmarkMarker((firstX + lastX) / 2, group.toList(), if (firstNumber == lastNumber) firstNumber.toString() else "$firstNumber–$lastNumber"); group = mutableListOf() } }
    for (i in lo until ordered.size) {
        val bookmark = ordered[i]
        val x = ((bookmark.timeMs - left) / span * width).toFloat()
        if (x > width) break
        if (bookmark.id == focusedId) { focused = BookmarkMarker(x, listOf(bookmark), (i + 1).toString()); continue }
        if (group.isNotEmpty() && x - firstX >= gap) flush()
        if (group.isEmpty()) { firstX = x; firstNumber = i + 1 }
        group += bookmark; lastX = x; lastNumber = i + 1
    }
    flush()
    focused?.let { result += it }
    return result
}
