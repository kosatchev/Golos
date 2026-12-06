package com.dimowner.audiorecorder.v2.transcription

import com.dimowner.audiorecorder.v2.editing.AudioSegment

/** Source coordinates. Only words intersecting the request are replaced; other tokens stay exact. */
internal object TranscriptFragmentPatch {
    data class Replacement(val range: AudioSegment, val tokens: List<SpeechToken>)
    private data class TextEdit(val from: Int, val until: Int, val insert: String)
    private data class Word(val word: TranscriptWord, val from: Int, val until: Int)

    private fun punctuation(char: Char) = when (Character.getType(char)) {
        Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
        Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        Character.OTHER_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt() -> true
        else -> false
    }

    private fun opening(char: Char) = char == '"' || char == '\'' ||
        Character.getType(char) == Character.START_PUNCTUATION.toInt() ||
        Character.getType(char) == Character.INITIAL_QUOTE_PUNCTUATION.toInt()

    private fun sentenceMark(char: Char) = char in ".,;:!?…،؛؟。、，；：！？"

    /** Consume boundary signs only when the replacement supplies them; never cross another word. */
    private fun boundarySpan(original: String, words: List<Word>, from: Int, until: Int, insert: String): Pair<Int, Int> {
        val leftLimit = words.lastOrNull { it.until <= from }?.until ?: 0
        val rightLimit = words.firstOrNull { it.from >= until }?.from ?: original.length
        var left = from
        while (left > leftLimit && opening(original[left - 1])) left--
        val leading = insert.takeWhile(::opening)
        val leftOverlap = (minOf(from - left, leading.length) downTo 1).firstOrNull { size ->
            original.regionMatches(from - size, leading, 0, size)
        } ?: 0
        var right = until
        while (right < rightLimit && punctuation(original[right])) right++
        val trailing = insert.takeLastWhile(::punctuation)
        var consumed = 0
        if (trailing.any(::sentenceMark))
            while (until + consumed < right && sentenceMark(original[until + consumed])) consumed++
        val rightOverlap = (minOf(right - until - consumed, trailing.length) downTo 1).firstOrNull { size ->
            original.regionMatches(until + consumed, trailing, trailing.length - size, size)
        } ?: 0
        return from - leftOverlap to until + consumed + rightOverlap
    }

    private fun words(document: TimedTranscript, check: () -> Unit = {}): List<Word> {
        var cursor = 0
        return document.words().mapIndexed { index, word ->
            if (index % 1024 == 0) check()
            val from = document.text.indexOf(word.text, cursor)
            require(from >= cursor) { "Transcript text has no reliable word alignment" }
            cursor = from + word.text.length
            Word(word, from, cursor)
        }
    }

    fun ranges(document: TimedTranscript, selected: List<AudioSegment>): List<AudioSegment> {
        require(document.tokens.isNotEmpty()) { "Timed transcript required" }
        val words = words(document)
        val components = mutableListOf<TranscriptWord>()
        for (entry in words) {
            val word = entry.word
            val previous = components.lastOrNull()
            if (previous != null && word.startMs < previous.endMs)
                components[components.lastIndex] = previous.copy(endMs = maxOf(previous.endMs, word.endMs))
            else components += word
        }
        val expanded = selected.flatMap { it.voices().map { voice ->
            val start = voice.sourceStartUs / 1000
            val end = ((voice.sourceStartUs + it.durationUs + 999) / 1000).coerceAtMost(document.durationMs)
            var first = start; var last = end
            for (word in components) if (wordOverlaps(word, start, end)) {
                first = minOf(first, word.startMs); last = maxOf(last, word.endMs)
            }
            AudioSegment(first, last)
        } }.sortedBy { it.start }
        val result = mutableListOf<AudioSegment>()
        for (range in expanded) {
            val before = result.lastOrNull()
            if (before != null && range.start <= before.end)
                result[result.lastIndex] = AudioSegment(before.start, maxOf(before.end, range.end))
            else result += range
        }
        return result
    }

    /** Crop whole recognized words by their centre; context words never enter the replacement. */
    fun crop(tokens: List<SpeechToken>, range: AudioSegment): List<SpeechToken> {
        val groups = mutableListOf<MutableList<SpeechToken>>()
        for (token in tokens) {
            val boundary = token.text.replace('▁', ' ').firstOrNull()?.isWhitespace() == true
            if (groups.isEmpty() || boundary) groups += mutableListOf<SpeechToken>()
            groups.last() += token
        }
        return groups.filter { group ->
            val center = group.first().startMs + (group.maxOf { it.endMs } - group.first().startMs) / 2
            center >= range.start && center < range.end
        }.flatten().map { it.copy(startMs = it.startMs.coerceIn(range.start, range.end), endMs = it.endMs.coerceIn(range.start, range.end)) }
    }

    fun apply(document: TimedTranscript, replacements: List<Replacement>, check: () -> Unit = {}): TimedTranscript {
        require(replacements.isNotEmpty())
        check()
        val words = words(document, check)
        val ranges = replacements.map { it.range }
        require(ranges.zipWithNext().all { (a, b) -> a.end <= b.start })
        fun overlaps(token: SpeechToken, range: AudioSegment) = token.startMs < range.end &&
            (token.endMs > range.start || token.startMs == token.endMs && token.startMs >= range.start)
        val tokens = document.tokens.filterIndexed { index, token ->
            if (index % 1024 == 0) check()
            ranges.none { overlaps(token, it) }
        }.toMutableList()
        val edits = replacements.map { replacement ->
            check()
            val range = replacement.range
            require(range.start >= 0 && range.end <= document.durationMs)
            require(replacement.tokens.all { it.startMs >= range.start && it.endMs <= range.end && it.endMs >= it.startMs })
            tokens += replacement.tokens
            val replaced = words.filter { wordOverlaps(it.word, range.start, range.end) }
            var from = replaced.firstOrNull()?.from ?: words.firstOrNull { it.word.startMs >= range.end }?.from ?: document.text.length
            var until = replaced.lastOrNull()?.until ?: from
            val insert = document.copy(tokens = replacement.tokens).words().joinToString(" ") { it.text }
            if (replaced.isNotEmpty() && insert.isNotEmpty()) {
                val span = boundarySpan(document.text, words, from, until, insert)
                from = span.first; until = span.second
            }
            TextEdit(from, until, insert)
        }
        require(edits.zipWithNext().all { (a, b) -> a.until <= b.from }) {
            "Fragment replacements overlap in transcript text"
        }
        var text = document.text
        for ((from, until, insert) in edits.asReversed()) {
            check()
            val left = if (from == until && insert.isNotEmpty() && from > 0 && !text[from - 1].isWhitespace()) " " else ""
            val right = if (from == until && insert.isNotEmpty() && until < text.length && !text[until].isWhitespace()) " " else ""
            text = text.replaceRange(from, until, left + insert + right)
        }
        return document.copy(version = 2, text = text, tokens = tokens.sortedBy { it.startMs }).validated().also {
            // Validate only this edit result; legacy documents may legitimately omit punctuation.
            words(it, check)
        }
    }
}
