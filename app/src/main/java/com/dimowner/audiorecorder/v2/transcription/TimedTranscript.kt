package com.dimowner.audiorecorder.v2.transcription

import androidx.annotation.Keep
import com.google.gson.Gson
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.Reader
import java.io.StringReader
import java.io.ByteArrayOutputStream

/** Model timestamps are milliseconds; never inferred by evenly spacing the text. */
@Keep
data class SpeechToken(val id: Int, val text: String, val startMs: Long, val endMs: Long)
data class TranscriptWord(val text: String, val startMs: Long, val endMs: Long)
@Keep
data class TimedTranscript(
    val format: String = FORMAT, val version: Int = 2,
    val text: String, val sourceHash: String, val durationMs: Long,
    val engineId: String, val completedSamples: Long, val tokens: List<SpeechToken>,
    val bookmarks: List<AudioBookmark> = emptyList(),
) {
    val hasRecognition get() = text.isNotBlank() || tokens.isNotEmpty() || engineId.isNotBlank() || completedSamples > 0
    fun words(): List<TranscriptWord> {
        val words = mutableListOf<TranscriptWord>()
        var text = StringBuilder()
        var start = 0L; var end = 0L
        val bytes = ByteArrayOutputStream()
        fun flushBytes() { if (bytes.size() > 0) { text.append(bytes.toByteArray().toString(Charsets.UTF_8)); bytes.reset() } }
        fun finish() {
            flushBytes()
            if (text.isNotBlank()) words += TranscriptWord(text.toString().trim(), start, end)
            text = StringBuilder()
        }
        for (token in tokens) {
            val piece = token.text.replace('▁', ' ')
            if (piece.firstOrNull()?.isWhitespace() == true && (text.isNotEmpty() || bytes.size() > 0)) finish()
            if (text.isEmpty() && bytes.size() == 0) {
                start = token.startMs
                end = start
            }
            end = maxOf(end, token.endMs)
            if (piece.matches(BYTE_PIECE)) bytes.write(piece.substring(3, 5).toInt(16))
            else { flushBytes(); text.append(piece.trimStart()) }
        }
        finish()
        return words
    }

    fun encode(): String = Gson().toJson(this)
    /** Metadata and checkpoint text stay in Room; token data lives in individual rows. */
    fun metadataJson(): String = copy(tokens = emptyList(), bookmarks = emptyList()).encode()
    fun validated(): TimedTranscript = apply {
        require(format == FORMAT && version in 1..2)
        require(durationMs >= 0 && completedSamples >= 0 && text.length <= MAX_TEXT_CHARACTERS)
        require(sourceHash.isEmpty() || sourceHash.matches(Regex("[0-9a-f]{64}")))
        require(tokens.size <= MAX_TOKENS)
        require(bookmarks.size <= MAX_BOOKMARKS && bookmarks.map { it.id }.toSet().size == bookmarks.size)
        bookmarks.forEach { require(it.id.isNotBlank() && it.id.length <= 128 && it.timeMs in 0..durationMs && it.comment.length <= 4000) }
        var previous = 0L
        for (token in tokens) {
            require(token.text.length <= 4096 && token.startMs >= previous && token.endMs >= token.startMs)
            require(token.endMs <= durationMs)
            previous = token.startMs
        }
    }
    companion object {
        private val BYTE_PIECE = Regex("<0x[0-9A-Fa-f]{2}>")
        const val FORMAT = "golos-transcript"
        const val EXTENSION = ".golos"
        const val MIME_TYPE = "application/vnd.golos+json"
        const val LEGACY_EXTENSION = ".golos.json"
        fun isDocumentName(name: String) = name.endsWith(EXTENSION, true) || name.endsWith(LEGACY_EXTENSION, true)
        fun fileName(audioName: String) = audioName + EXTENSION
        internal const val MAX_TEXT_CHARACTERS = 20_000_000
        internal const val MAX_DOCUMENT_CHARACTERS = 64 * 1024 * 1024
        private const val MAX_TOKENS = 2_000_000
        private const val MAX_BOOKMARKS = 100_000

        fun decode(json: String): TimedTranscript {
            require(json.length <= MAX_DOCUMENT_CHARACTERS)
            return decode(StringReader(json))
        }

        /** Build the document directly, without a second JSON object tree of all tokens/text. */
        internal fun decode(reader: Reader): TimedTranscript {
            val input = JsonReader(TranscriptInput.json(reader))
            val gson = Gson()
            val tokenAdapter = gson.getAdapter(SpeechToken::class.java)
            val bookmarkAdapter = gson.getAdapter(AudioBookmark::class.java)
            val present = mutableSetOf<String>()
            var format = ""; var version = 0; var text = ""; var hash = ""; var duration = 0L
            var engine = ""; var completed = 0L
            var tokens: List<SpeechToken> = emptyList()
            var bookmarks: List<AudioBookmark> = emptyList()
            input.beginObject()
            while (input.hasNext()) {
                val name = input.nextName()
                when (name) {
                    "format" -> { format = input.nextString(); present += name }
                    "version" -> { version = input.nextInt(); present += name }
                    "text" -> {
                        text = input.nextString(); require(text.length <= MAX_TEXT_CHARACTERS); present += name
                    }
                    "sourceHash" -> { hash = input.nextString(); present += name }
                    "durationMs" -> { duration = input.nextLong(); present += name }
                    "engineId" -> { engine = input.nextString(); present += name }
                    "completedSamples" -> { completed = input.nextLong(); present += name }
                    "tokens" -> {
                        val rows = mutableListOf<SpeechToken>()
                        input.beginArray()
                        while (input.hasNext()) {
                            require(rows.size < MAX_TOKENS)
                            val row = requireNotNull(tokenAdapter.read(input))
                            require(row.text.length <= 4096)
                            rows += row
                        }
                        input.endArray(); tokens = rows; present += name
                    }
                    "bookmarks" -> {
                        val rows = mutableListOf<AudioBookmark>()
                        input.beginArray()
                        while (input.hasNext()) {
                            require(rows.size < MAX_BOOKMARKS)
                            val row = requireNotNull(bookmarkAdapter.read(input))
                            require(row.id.length <= 128 && row.comment.length <= 4000)
                            rows += row
                        }
                        input.endArray(); bookmarks = rows
                    }
                    else -> input.skipValue()
                }
            }
            input.endObject()
            require(input.peek() == JsonToken.END_DOCUMENT)
            require(present.containsAll(listOf("format", "version", "text", "sourceHash", "durationMs", "engineId", "completedSamples", "tokens")))
            return TimedTranscript(format, version, text, hash, duration, engine, completed, tokens, bookmarks).validated()
        }
    }
}

/** Prepared once per word list; prefer the latest-starting interval that still covers the time. */
internal class TranscriptWordLookup(words: List<TranscriptWord>) {
    private val starts = LongArray(words.size) { words[it].startMs }
    private val leaves = Integer.highestOneBit((words.size - 1).coerceAtLeast(1)) shl 1
    private val ends = LongArray(leaves * 2) { Long.MIN_VALUE }
    init {
        words.forEachIndexed { index, word -> ends[leaves + index] = word.endMs }
        for (node in leaves - 1 downTo 1) ends[node] = maxOf(ends[node * 2], ends[node * 2 + 1])
    }
    fun at(position: Long): Int {
        var low = 0; var high = starts.size
        while (low < high) { val mid = (low + high) ushr 1
            if (starts[mid] <= position) low = mid + 1 else high = mid }
        return lastActive(1, 0, leaves - 1, low - 1, position)
    }
    private fun lastActive(node: Int, left: Int, right: Int, limit: Int, position: Long): Int {
        if (left > limit || ends[node] <= position) return -1
        if (left == right) return left
        val mid = (left + right) ushr 1
        val later = lastActive(node * 2 + 1, mid + 1, right, limit, position)
        return if (later >= 0) later else lastActive(node * 2, left, mid, limit, position)
    }
}

// Convenience for isolated queries; animation and interaction owners reuse their prepared lookup.
internal fun wordAt(words: List<TranscriptWord>, position: Long): Int = TranscriptWordLookup(words).at(position)
internal fun wordOverlaps(word: TranscriptWord, a: Long, b: Long): Boolean =
    if (word.startMs == word.endMs) word.startMs >= a && word.startMs < b
    else word.startMs < b && word.endMs > a
