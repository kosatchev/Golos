package com.dimowner.audiorecorder.v2.transcription

import java.text.Normalizer
import java.util.Locale
import com.dimowner.audiorecorder.v2.audio.PlaybackInterval

internal data class TranscriptMatch(val firstWord: Int, val lastWord: Int) {
    val words get() = firstWord..lastWord
}

/** Normalized offsets always point back to displayed words, never to tokenizer fragments. */
internal class TranscriptSearchIndex(labels: List<String>) {
    private val text: String
    private val origins: IntArray

    init {
        val value = StringBuilder()
        val mapping = ArrayList<Int>()
        labels.forEachIndexed { word, label ->
            val normalized = normalize(label)
            if (normalized.isNotEmpty()) {
                if (value.isNotEmpty()) { value.append(' '); mapping += word }
                value.append(normalized)
                repeat(normalized.length) { mapping += word }
            }
        }
        text = value.toString()
        origins = mapping.toIntArray()
    }

    fun find(query: String, scope: IntRange? = null): List<TranscriptMatch> {
        val needle = normalize(query)
        if (needle.isEmpty() || scope?.isEmpty() == true) return emptyList()
        val results = ArrayList<TranscriptMatch>()
        var offset = 0
        while (offset <= text.length - needle.length) {
            val at = text.indexOf(needle, offset)
            if (at < 0) break
            val match = TranscriptMatch(origins[at], origins[at + needle.length - 1])
            if ((scope == null || match.firstWord in scope && match.lastWord in scope) && results.lastOrNull() != match) {
                results += match
            }
            offset = at + 1
        }
        return results
    }

    companion object {
        fun normalize(input: String): String {
            val folded = Normalizer.normalize(input, Normalizer.Form.NFC).lowercase(Locale.ROOT).replace('ё', 'е')
            val out = StringBuilder()
            var i = 0
            while (i < folded.length) {
                val code = folded.codePointAt(i)
                i += Character.charCount(code)
                if (Character.isLetterOrDigit(code) || Character.getType(code) == Character.NON_SPACING_MARK.toInt()) {
                    out.appendCodePoint(code)
                } else if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
            }
            return out.toString().trimEnd()
        }
    }
}

internal data class TranscriptWordSelection(val first: Int, val last: Int = first) {
    init { require(first >= 0 && last >= first) }
    fun bounds(words: List<TranscriptWord>): Pair<Long, Long>? {
        if (last !in words.indices) return null
        val a = words[first].startMs
        val b = words.subList(first, last + 1).maxOf { it.endMs }
        return (a to b).takeIf { a < b }
    }
}

/** The highlighted word is the pivot, even when the viewport is holding a group still. */
internal fun transcriptBoundaryAtWord(words: List<TranscriptWord>, index: Int,
    positionMs: Long, interval: PlaybackInterval): Pair<Long, Long>? {
    val word = words.getOrNull(index) ?: return null
    val current = wordAt(words, positionMs)
    if (current == index) return null
    val start = if (current >= 0) index < current else word.startMs < positionMs
    val next = interval.marker(if (start) word.startMs else word.endMs, start)
        ?: interval.marker(if (start) word.endMs else word.startMs, !start) ?: return null
    return next.start to next.end
}

internal fun transcriptWordScope(words: List<TranscriptWord>, a: Long, b: Long): IntRange {
    val first = words.indexOfFirst { wordOverlaps(it, a, b) }
    val last = words.indexOfLast { wordOverlaps(it, a, b) }
    return if (first >= 0) first..last else IntRange.EMPTY
}

internal class SearchableTranscript(val text: String, val timedWords: List<TranscriptWord> = emptyList()) {
    val plainRanges = if (timedWords.isEmpty()) Regex("\\S+").findAll(text).map { it.range }.toList() else emptyList()
    val labels = if (timedWords.isNotEmpty()) timedWords.map { it.text } else plainRanges.map { text.substring(it) }
    val index = TranscriptSearchIndex(labels)
    val timed get() = timedWords.isNotEmpty()
}
