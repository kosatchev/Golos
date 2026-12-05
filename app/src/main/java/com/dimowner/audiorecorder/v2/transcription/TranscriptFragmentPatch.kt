package com.dimowner.audiorecorder.v2.transcription

import com.dimowner.audiorecorder.v2.editing.AudioSegment

/** Source coordinates. Only words intersecting the request are replaced; other tokens stay exact. */
internal object TranscriptFragmentPatch {
    data class Replacement(val range: AudioSegment, val tokens: List<SpeechToken>)
    private data class Word(val word: TranscriptWord, val from: Int, val until: Int)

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
        var text = document.text
        for (replacement in replacements.asReversed()) {
            check()
            val range = replacement.range
            require(range.start >= 0 && range.end <= document.durationMs)
            require(replacement.tokens.all { it.startMs >= range.start && it.endMs <= range.end && it.endMs >= it.startMs })
            tokens += replacement.tokens
            val replaced = words.filter { wordOverlaps(it.word, range.start, range.end) }
            val from = replaced.firstOrNull()?.from ?: words.firstOrNull { it.word.startMs >= range.end }?.from ?: document.text.length
            val until = replaced.lastOrNull()?.until ?: from
            val insert = document.copy(tokens = replacement.tokens).words().joinToString(" ") { it.text }
            val left = if (replaced.isEmpty() && insert.isNotEmpty() && from > 0 && !text[from - 1].isWhitespace()) " " else ""
            val right = if (replaced.isEmpty() && insert.isNotEmpty() && until < text.length && !text[until].isWhitespace()) " " else ""
            text = text.replaceRange(from, until, left + insert + right)
        }
        return document.copy(version = 2, text = text, tokens = tokens.sortedBy { it.startMs }).validated()
    }
}
