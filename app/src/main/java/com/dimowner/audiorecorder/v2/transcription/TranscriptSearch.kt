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

    fun find(query: String, scope: IntRange? = null): List<TranscriptMatch> = buildList {
        scan(query, scope) { match, _ -> add(match) }
    }

    fun find(query: String, scope: TranscriptWordScope): List<TranscriptMatch> = buildList {
        if (!scope.isEmpty()) scan(query, null) { match, _ -> if (scope.contains(match)) add(match) }
    }

    /** Keep displayed-word grouping, mapping each hit by normalized character position. */
    fun matchingWordStarts(query: String, timed: TranscriptSearchIndex): List<Int?> = buildList {
        val aligned = text == timed.text
        scan(query, null) { _, offset -> add(if (aligned) timed.origins[offset] else null) }
    }

    private inline fun scan(query: String, scope: IntRange?, emit: (TranscriptMatch, Int) -> Unit) {
        val needle = normalize(query)
        if (needle.isEmpty() || scope?.isEmpty() == true) return
        var previous: TranscriptMatch? = null
        var offset = 0
        while (offset <= text.length - needle.length) {
            val at = text.indexOf(needle, offset)
            if (at < 0) break
            val match = TranscriptMatch(origins[at], origins[at + needle.length - 1])
            if ((scope == null || match.firstWord in scope && match.lastWord in scope) && previous != match) {
                emit(match, at)
                previous = match
            }
            offset = at + 1
        }
    }

    companion object {
        fun normalize(input: String, check: () -> Unit = {}): String {
            check()
            val folded = Normalizer.normalize(input, Normalizer.Form.NFC).lowercase(Locale.ROOT).replace('ё', 'е')
            val out = StringBuilder()
            var i = 0
            while (i < folded.length) {
                if (i % 4096 == 0) check()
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
    positionMs: Long, interval: PlaybackInterval, current: Int = wordAt(words, positionMs)): Pair<Long, Long>? {
    val word = words.getOrNull(index) ?: return null
    if (current == index) return null
    val start = if (current >= 0) index < current else word.startMs < positionMs
    val next = interval.marker(if (start) word.startMs else word.endMs, start)
        ?: interval.marker(if (start) word.endMs else word.startMs, !start) ?: return null
    return next.start to next.end
}

/** Prefix counts keep exact, potentially disjoint membership and constant-time phrase checks. */
internal class TranscriptWordScope(private val excluded: IntArray) {
    fun isEmpty() = excluded.last() == excluded.lastIndex
    fun includes(index: Int) = index >= 0 && index + 1 < excluded.size && excluded[index] == excluded[index + 1]
    fun contains(match: TranscriptMatch) = match.firstWord >= 0 && match.lastWord + 1 < excluded.size &&
        excluded[match.firstWord] == excluded[match.lastWord + 1]
}

internal fun transcriptWordScope(words: List<TranscriptWord>, a: Long, b: Long): TranscriptWordScope {
    val excluded = IntArray(words.size + 1)
    words.forEachIndexed { index, word ->
        excluded[index + 1] = excluded[index] + if (wordOverlaps(word, a, b)) 0 else 1
    }
    return TranscriptWordScope(excluded)
}

internal class SearchableTranscript(val text: String, val timedWords: List<TranscriptWord> = emptyList()) {
    val plainRanges = if (timedWords.isEmpty()) Regex("\\S+").findAll(text).map { it.range }.toList() else emptyList()
    val labels = if (timedWords.isNotEmpty()) timedWords.map { it.text } else plainRanges.map { text.substring(it) }
    val index = TranscriptSearchIndex(labels)
    val timed get() = timedWords.isNotEmpty()
}
