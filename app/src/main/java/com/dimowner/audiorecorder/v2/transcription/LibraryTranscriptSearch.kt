package com.dimowner.audiorecorder.v2.transcription

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.sqlite.db.SupportSQLiteQuery
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import javax.inject.Inject
import java.util.concurrent.Callable

/** Retain the schema-9 FTS table and its transactional triggers for database compatibility. */
@Fts4(contentEntity = Transcript::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "transcript_search")
data class TranscriptSearchDocument(val text: String)

data class LibraryTranscriptMatch(val startMs: Long?)

class LibraryTranscriptSearch @Inject constructor(private val database: AppDatabase) {
    /**
     * FTS word prefixes cannot safely prefilter substring matches or the shared Unicode folding.
     * Stream qualified IDs, read each text in bounded chunks and paginate after reader normalization.
     */
    internal fun matchingRecordIds(query: SupportSQLiteQuery, text: String, offset: Long, limit: Int,
        check: () -> Unit): List<Long> {
        val needle = TranscriptSearchIndex.normalize(text, check)
        if (needle.isEmpty() || limit <= 0) return emptyList()
        val result = mutableListOf<Long>()
        var remaining = offset
        database.recordDao().getTranscriptSearchCandidates(query).use { cursor ->
            while (cursor.moveToNext()) {
                check()
                val id = cursor.getLong(0)
                val document = database.transcriptDao().searchText(id, check)
                if (!TranscriptSearchIndex.normalize(document, check).contains(needle)) continue
                if (remaining > 0) { remaining--; continue }
                result += id
                if (result.size >= limit) break
            }
        }
        return result
    }

    fun matches(id: Long, query: String): List<LibraryTranscriptMatch> {
        // Capture text and timestamps together, then build indexes outside the read transaction.
        val document = database.runInTransaction(Callable {
            val dao = database.transcriptDao()
            val row = dao.get(id) ?: return@Callable null
            TimedTranscript(text = row.text, sourceHash = row.sourceHash,
                durationMs = row.audioDurationMs, engineId = row.engineId, completedSamples = row.completedSamples,
                tokens = dao.tokenRows(id).map { it.token() })
        }) ?: return emptyList()
        val words = document.words()
        val plain = SearchableTranscript(document.text)
        val timed = TranscriptSearchIndex(words.map { it.text })
        return plain.index.matchingWordStarts(query, timed).map { word ->
            LibraryTranscriptMatch(word?.let { words[it].startMs })
        }
    }
}
