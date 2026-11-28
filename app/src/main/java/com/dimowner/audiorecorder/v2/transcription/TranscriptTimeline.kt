package com.dimowner.audiorecorder.v2.transcription

import com.dimowner.audiorecorder.v2.editing.AudioSegment
import com.dimowner.audiorecorder.v2.editing.timelineDuration
import kotlin.math.roundToLong

/** In-memory word positions for an editor draft. The saved source document is never rewritten. */
internal fun SearchableTranscript.onTimeline(segments: List<AudioSegment>, checkCancellation: () -> Unit = {}): SearchableTranscript {
    if (!timed) return this // A text-only document has no alignment to transform.
    require(segments.isNotEmpty())
    checkCancellation()
    val duration = segments.timelineDuration
    if (segments.first().firstUs == 0L && segments.none { !it.layers.isNullOrEmpty() } &&
        segments.zipWithNext().all { (a, b) -> a.lastUs == b.firstUs } && timedWords.all { it.endMs <= duration }) return this
    val endPrefix = LongArray(timedWords.size)
    timedWords.forEachIndexed { i, word -> endPrefix[i] = maxOf(word.endMs * 1000, if (i > 0) endPrefix[i - 1] else 0) }
    val fragments = mutableMapOf<Int, MutableList<TranscriptWord>>()
    var offsetUs = 0L
    for (segment in segments) {
        checkCancellation()
        // A crossfade has several source voices occupying the same working interval.
        for (voice in segment.voices()) {
            val from = voice.sourceStartUs
            val until = from + segment.durationUs
            var lo = 0; var hi = timedWords.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (endPrefix[mid] < from) lo = mid + 1 else hi = mid
            }
            var i = lo
            while (i < timedWords.size && timedWords[i].startMs * 1000 < until) {
                if (i % 1024 == 0) checkCancellation()
                val word = timedWords[i]
                val a = maxOf(word.startMs * 1000, from)
                val b = minOf(word.endMs * 1000, until)
                val point = word.startMs == word.endMs && word.startMs * 1000 >= from
                if (a < b || point) {
                    val start = ((offsetUs + a - from) / 1000.0).roundToLong().coerceIn(0, duration)
                    val end = ((offsetUs + b - from) / 1000.0).roundToLong().coerceIn(start, duration)
                    fragments.getOrPut(i) { mutableListOf() } += word.copy(startMs = start, endMs = end)
                }
                i++
            }
        }
        offsetUs += segment.durationUs
    }
    val result = mutableListOf<Pair<Int, TranscriptWord>>()
    for ((index, pieces) in fragments) {
        checkCancellation()
        var last: TranscriptWord? = null
        for (piece in pieces.sortedBy { it.startMs }) {
            val before = last
            if (before != null && piece.startMs <= before.endMs + 1) {
                last = before.copy(endMs = maxOf(before.endMs, piece.endMs))
            } else {
                if (before != null) result += index to before
                last = piece
            }
        }
        last?.let { result += index to it }
    }
    val words = result.sortedWith(compareBy<Pair<Int, TranscriptWord>> { it.second.startMs }.thenBy { it.first }).map { it.second }
    return SearchableTranscript(words.joinToString(" ") { it.text }, words)
}
