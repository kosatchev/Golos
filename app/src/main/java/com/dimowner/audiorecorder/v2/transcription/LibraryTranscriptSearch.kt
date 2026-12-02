package com.dimowner.audiorecorder.v2.transcription

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import javax.inject.Inject

/** External-content triggers maintain the index in the transaction of every transcript write. */
@Fts4(contentEntity = Transcript::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "transcript_search")
data class TranscriptSearchDocument(val text: String)

data class LibraryTranscriptMatch(val startMs: Long?)

class LibraryTranscriptSearch @Inject constructor(private val database: AppDatabase) {
    fun matches(id: Long, query: String): List<LibraryTranscriptMatch> {
        val row = database.transcriptDao().get(id) ?: return emptyList()
        val words = TimedTranscript(text = row.text, sourceHash = row.sourceHash,
            durationMs = row.audioDurationMs, engineId = row.engineId, completedSamples = row.completedSamples,
            tokens = database.transcriptDao().tokenRows(id).map { it.token() }).words()
        val plain = SearchableTranscript(row.text)
        val timed = SearchableTranscript(row.text, words)
        val aligned = words.isNotEmpty() && TranscriptSearchIndex.normalize(plain.labels.joinToString(" ")) ==
            TranscriptSearchIndex.normalize(timed.labels.joinToString(" "))
        val timedMatches = if (aligned) timed.index.find(query) else emptyList()
        return plain.index.find(query).mapIndexed { index, _ ->
            LibraryTranscriptMatch(timedMatches.getOrNull(index)?.let { words[it.firstWord].startMs })
        }
    }
    companion object {
        /** MATCH is only a candidate index; the shared phrase matcher verifies the hits. */
        fun expression(query: String): String? {
            val cleaned = buildString {
                query.codePoints().toArray().forEach { code ->
                    if (Character.isLetterOrDigit(code)) appendCodePoint(code) else append(' ')
                }
            }
            val terms = cleaned.split(' ').filter { it.isNotEmpty() }
            val quote = 34.toChar()
            return terms.takeIf { it.isNotEmpty() }?.joinToString(" ") { "$quote$it$quote*" }
        }
    }
}
