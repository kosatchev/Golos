package com.dimowner.audiorecorder.v2.transcription

import com.dimowner.audiorecorder.v2.editing.AudioSegment
import kotlin.math.roundToLong

/** Transform canonical token coordinates as well as bookmarks when an edited file is committed. */
fun TimedTranscript.edited(segments: List<AudioSegment>, hash: String, duration: Long,
    check: () -> Unit = {}, leadingMs: Long = 0): TimedTranscript {
    val fragments = mutableMapOf<Int, MutableList<SpeechToken>>()
    // End times need not be monotonic (tokens from two crossfade voices can overlap).
    val prefix = LongArray(tokens.size)
    tokens.forEachIndexed { i, token -> prefix[i] = maxOf(token.endMs * 1000, if (i > 0) prefix[i - 1] else 0) }
    var offset = leadingMs * 1000
    for (segment in segments) {
        check()
        for (voice in segment.voices()) {
            val from = voice.sourceStartUs
            val until = from + segment.durationUs
            var low = 0; var high = tokens.size
            while (low < high) {
                val middle = (low + high) ushr 1
                if (prefix[middle] < from) low = middle + 1 else high = middle
            }
            var i = low
            while (i < tokens.size && tokens[i].startMs * 1000 < until) {
                if (i % 1024 == 0) check()
                val token = tokens[i]
                val a = maxOf(from, token.startMs * 1000)
                val b = minOf(until, token.endMs * 1000)
                if (a < b || token.startMs == token.endMs && a == token.startMs * 1000) {
                    val start = ((offset + a - from) / 1000.0).roundToLong().coerceIn(0, duration)
                    val end = ((offset + b - from) / 1000.0).roundToLong().coerceIn(start, duration)
                    fragments.getOrPut(i) { mutableListOf() } += token.copy(startMs = start, endMs = end)
                }
                i++
            }
        }
        offset += segment.durationUs
    }
    val projected = fragments.flatMap { (index, pieces) ->
        val merged = mutableListOf<SpeechToken>()
        for (piece in pieces.sortedBy { it.startMs }) {
            val last = merged.lastOrNull()
            if (last != null && piece.startMs <= last.endMs + 1) merged[merged.lastIndex] = last.copy(endMs = maxOf(last.endMs, piece.endMs))
            else merged += piece
        }
        merged.map { index to it }
    }.sortedWith(compareBy<Pair<Int, SpeechToken>> { it.second.startMs }.thenBy { it.first }).map { it.second }
    val transformed = copy(version = 2, sourceHash = hash, durationMs = duration, tokens = projected,
        completedSamples = if (hasRecognition) duration * 16 else 0,
        bookmarks = bookmarks.onTimeline(segments).map { it.copy(timeMs = (it.timeMs + leadingMs).coerceAtMost(duration)) })
    val unchangedTime = segments.first().firstUs == 0L && segments.none { !it.layers.isNullOrEmpty() } &&
        segments.zipWithNext().all { (a, b) -> a.lastUs == b.firstUs } && segments.last().lastUs == durationMs * 1000
    // Legacy text-only documents have no alignment to cut; retain their text without inventing timing.
    return transformed.copy(text = if (tokens.isEmpty() || unchangedTime) text else transformed.words().joinToString(" ") { it.text }).validated()
}
