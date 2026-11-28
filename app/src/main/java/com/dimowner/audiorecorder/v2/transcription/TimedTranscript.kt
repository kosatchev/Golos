package com.dimowner.audiorecorder.v2.transcription

import androidx.annotation.Keep
import com.google.gson.Gson
import com.google.gson.JsonParser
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
            if (text.isEmpty() && bytes.size() == 0) start = token.startMs
            end = token.endMs.coerceAtLeast(start)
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
        require(durationMs >= 0 && completedSamples >= 0 && text.length <= 20_000_000)
        require(sourceHash.isEmpty() || sourceHash.matches(Regex("[0-9a-f]{64}")))
        require(tokens.size <= 2_000_000)
        require(bookmarks.size <= 100_000 && bookmarks.map { it.id }.toSet().size == bookmarks.size)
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
        fun decode(json: String): TimedTranscript {
            require(json.length <= 64 * 1024 * 1024)
            val root = JsonParser.parseString(json).asJsonObject
            require(listOf("format", "version", "text", "sourceHash", "durationMs", "engineId", "completedSamples", "tokens").all { root.has(it) && !root[it].isJsonNull })
            if (!root.has("bookmarks")) root.add("bookmarks", com.google.gson.JsonArray())
            require(!root["bookmarks"].isJsonNull)
            return Gson().fromJson(root, TimedTranscript::class.java).validated()
        }
    }
}

internal fun wordAt(words: List<TranscriptWord>, position: Long): Int {
    var low = 0; var high = words.size
    while (low < high) { val mid = (low + high) ushr 1
        if (words[mid].startMs <= position) low = mid + 1 else high = mid }
    return (low - 1).takeIf { it >= 0 && position < words[it].endMs } ?: -1
}
internal fun wordOverlaps(word: TranscriptWord, a: Long, b: Long): Boolean =
    if (word.startMs == word.endMs) word.startMs >= a && word.startMs < b
    else word.startMs < b && word.endMs > a
