package com.dimowner.audiorecorder.v2.app.components

import com.dimowner.audiorecorder.v2.transcription.AudioBookmark
import com.dimowner.audiorecorder.v2.transcription.numberedOrder

internal data class BookmarkMarker(val x: Float, val firstNumber: Int, val lastNumber: Int,
    val bookmark: AudioBookmark?) {
    val label get() = if (firstNumber == lastNumber) firstNumber.toString() else "$firstNumber–$lastNumber"
}

internal fun bookmarkMarkers(bookmarks: List<AudioBookmark>, position: Double, span: Double,
    width: Float, gap: Float): List<BookmarkMarker> {
    if (span <= 0 || width <= 0) return emptyList()
    val left = position - span / 2
    val result = mutableListOf<BookmarkMarker>()
    var sum = 0f; var count = 0; var first = 0; var last = 0; var single: AudioBookmark? = null; var lastX = 0f
    fun flush() { if (count > 0) result += BookmarkMarker(sum / count, first, last, single.takeIf { count == 1 }) }
    bookmarks.numberedOrder().forEachIndexed { index, bookmark ->
        val x = ((bookmark.timeMs - left) / span * width).toFloat()
        if (x in 0f..width) {
            if (count > 0 && x - lastX >= gap) { flush(); count = 0; sum = 0f }
            if (count == 0) { first = index + 1; single = bookmark }
            count++; sum += x; last = index + 1; lastX = x
        }
    }
    flush()
    return result
}
