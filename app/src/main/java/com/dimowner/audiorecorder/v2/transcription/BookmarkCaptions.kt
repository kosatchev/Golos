package com.dimowner.audiorecorder.v2.transcription

import java.security.MessageDigest
import kotlin.math.abs

/** A reusable index over actual word intervals; text-only documents never get synthetic timing. */
class BookmarkCaptionIndex(val words: List<TranscriptWord>) {
    private val furthest = IntArray(words.size)
    init {
        require(words.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
        words.indices.forEach { i -> furthest[i] = if (i > 0 && words[furthest[i - 1]].endMs >= words[i].endMs) furthest[i - 1] else i }
    }
    private fun after(time: Long): Int {
        var lo = 0; var hi = words.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (words[mid].startMs <= time) lo = mid + 1 else hi = mid }
        return lo
    }
    fun caption(timeMs: Long): String? {
        if (words.isEmpty() || timeMs < 0) return null
        val next = after(timeMs)
        val previous = if (next > 0) furthest[next - 1] else -1
        val index = when {
            previous >= 0 && timeMs <= words[previous].endMs -> previous
            previous < 0 -> next
            next == words.size -> previous
            timeMs - words[previous].endMs <= words[next].startMs - timeMs -> previous
            else -> next
        }
        val anchor = words[index]
        val distance = maxOf(anchor.startMs - timeMs, timeMs - anchor.endMs, 0L)
        if (distance > 5000 || anchor.text.isBlank() || anchor.text.length > 200) return null
        var first = index; var last = index
        fun endsSentence(i: Int) = words[i].text.trimEnd().lastOrNull() in listOf('.', '!', '?', '…')
        repeat(28) {
            val canLeft = first > 0 && !endsSentence(first - 1) && words[first].startMs - words[first - 1].endMs <= 1000
            val canRight = last < words.lastIndex && !endsSentence(last) && words[last + 1].startMs - words[last].endMs <= 1000
            val leftSize = if (canLeft) words.subList(first - 1, last + 1).sumOf { it.text.trim().length + 1 } - 1 else Int.MAX_VALUE
            val rightSize = if (canRight) words.subList(first, last + 2).sumOf { it.text.trim().length + 1 } - 1 else Int.MAX_VALUE
            if (canLeft && leftSize <= 200 && (index - first <= last - index || !canRight || rightSize > 200)) first--
            else if (canRight && rightSize <= 200) last++
            else return@repeat
        }
        return words.subList(first, last + 1).joinToString(" ") { it.text.trim() }.replace(Regex("\\s+"), " ").trim().takeIf(String::isNotEmpty)
    }

    /** Boundary number is the word before which a decorative divider is drawn (size = trailing). */
    fun boundary(timeMs: Long): Int {
        if (words.isEmpty()) return 0
        val next = after(timeMs)
        if (next == 0) return 0
        val previous = next - 1
        val word = words[previous]
        if (timeMs >= word.endMs) return next
        return if (abs(timeMs - word.startMs) <= abs(word.endMs - timeMs)) previous else next
    }
}

fun bookmarkDividers(words: List<TranscriptWord>, bookmarks: List<AudioBookmark>): Map<Int, List<AudioBookmark>> {
    if (words.isEmpty()) return emptyMap()
    val index = BookmarkCaptionIndex(words)
    return bookmarks.numberedOrder().groupBy { index.boundary(it.timeMs) }
}

/** Independent of bookmarks, so concurrent additions do not invalidate an unrelated caption patch. */
fun bookmarkTextRevision(document: TimedTranscript): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun part(value: String) { digest.update(value.length.toString().toByteArray()); digest.update(0.toByte()); digest.update(value.toByteArray(Charsets.UTF_8)) }
    part(document.sourceHash); part(document.durationMs.toString()); part(document.text)
    document.tokens.forEach { part(it.text); part(it.startMs.toString()); part(it.endMs.toString()) }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
