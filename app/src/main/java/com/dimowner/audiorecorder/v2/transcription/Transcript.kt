package com.dimowner.audiorecorder.v2.transcription

import androidx.room.*
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.io.ByteArrayOutputStream

@Entity(tableName = "transcripts", foreignKeys = [ForeignKey(
    entity = RecordEntity::class, parentColumns = ["id"], childColumns = ["recordId"], onDelete = ForeignKey.CASCADE,
)])
data class Transcript(
    @PrimaryKey val recordId: Long,
    val state: String = QUEUED,
    val language: String = "auto",
    val progress: Int = 0,
    val completedSamples: Long = 0,
    val text: String = "",
    @ColumnInfo(defaultValue = "''") val alignmentJson: String = "",
    val sourceHash: String = "",
    val sidecarPath: String = "",
    val previousSidecarPath: String = "",
    val fileError: String = "",
    val error: String = "",
    val batch: Long = 0,
    @ColumnInfo(defaultValue = "'preparing'") val phase: String = "preparing",
    @ColumnInfo(defaultValue = "0") val audioDurationMs: Long = 0,
    // Keep the SQL default stable for Room v6; new requests explicitly select their model.
    @ColumnInfo(defaultValue = "'${SpeechModel.ID}'") val engineId: String = RecognitionModel.bundled.id,
    @ColumnInfo(defaultValue = "0") val alignmentRevision: Long = 0,
) {
    companion object {
        const val EXISTING_TEXT = "existing-txt:v1"
        const val DOCUMENT = "document"
        const val QUEUED = "queued"
        const val RUNNING = "running"
        const val DONE = "done"
        const val CANCELLED = "cancelled"
        const val FAILED = "failed"
    }
}

/** Separate rows keep long transcripts below Android's CursorWindow per-row limit. */
@Entity(tableName = "transcript_tokens", primaryKeys = ["recordId", "position"], foreignKeys = [ForeignKey(
    entity = Transcript::class, parentColumns = ["recordId"], childColumns = ["recordId"], onDelete = ForeignKey.CASCADE)])
data class TranscriptToken(val recordId: Long, val position: Int, val tokenId: Int, val text: String,
    val startMs: Long, val endMs: Long) {
    fun token() = SpeechToken(tokenId, text, startMs, endMs)
}
fun List<SpeechToken>.rows(recordId: Long, offset: Int = 0) = mapIndexed { index, token ->
    TranscriptToken(recordId, offset + index, token.id, token.text, token.startMs, token.endMs)
}

data class TranscriptStatus(
    val recordId: Long, val state: String, val language: String, val progress: Int,
    val error: String, val fileError: String, val batch: Long, val phase: String = "preparing", val audioDurationMs: Long = 0, val hasText: Boolean = false, val textPath: String = "",
) {
    val active get() = state == Transcript.QUEUED || state == Transcript.RUNNING
}

// Keep the persisted v8 layout, including independent text/alignment checkpoints. Never put
// either unbounded column in a CursorWindow: old rows can already exceed its per-row limit.
private const val TRANSCRIPT_HEADER = "recordId, state, language, progress, completedSamples, " +
    "'' AS text, '' AS alignmentJson, sourceHash, sidecarPath, previousSidecarPath, fileError, " +
    "error, batch, phase, audioDurationMs, engineId, alignmentRevision"
private const val TRANSCRIPT_CHUNK_BYTES = 64 * 1024

data class TranscriptPayload(val text: ByteArray?, val alignmentJson: ByteArray?)

@Dao
interface TranscriptDao {
    @Query("SELECT * FROM transcript_tokens WHERE recordId = :id ORDER BY position")
    fun tokenRows(id: Long): List<TranscriptToken>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun insertTokens(tokens: List<TranscriptToken>)
    @Query("DELETE FROM transcript_tokens WHERE recordId = :id") fun deleteTokens(id: Long)
    @Query("DELETE FROM transcripts WHERE recordId = :id") fun delete(id: Long)
    @Query("SELECT recordId, state, language, progress, error, fileError, batch, phase, audioDurationMs, (text != '' OR (state = 'done' AND (sidecarPath != '' OR previousSidecarPath != ''))) AS hasText, sidecarPath AS textPath FROM transcripts")
    fun observeStatuses(): Flow<List<TranscriptStatus>>
    @Query("SELECT $TRANSCRIPT_HEADER FROM transcripts WHERE recordId = :id")
    fun header(id: Long): Transcript?
    @Query("SELECT $TRANSCRIPT_HEADER FROM transcripts WHERE recordId = :id")
    fun observeHeader(id: Long): Flow<Transcript?>
    // Android's cursor adapter may return null for a zero-length BLOB. Make the empty/end
    // case SQL NULL explicitly so Room does not call the non-null getBlob adapter for it.
    @Query("SELECT NULLIF(substr(CAST(text AS BLOB), :start, :size), X'') AS text, " +
        "NULLIF(substr(CAST(alignmentJson AS BLOB), :start, :size), X'') AS alignmentJson FROM transcripts WHERE recordId = :id")
    fun payload(id: Long, start: Int, size: Int): TranscriptPayload?

    @Query("SELECT NULLIF(substr(CAST(text AS BLOB), :start, :size), X'') FROM transcripts WHERE recordId = :id")
    fun searchTextChunk(id: Long, start: Int, size: Int): ByteArray?

    /** Text alone, in one snapshot; no unbounded field may enter Android CursorWindow. */
    @Transaction fun searchText(id: Long, check: () -> Unit): String {
        val text = ByteArrayOutputStream()
        var start = 1
        do {
            check()
            val chunk = searchTextChunk(id, start, TRANSCRIPT_CHUNK_BYTES)
            chunk?.let { text.write(it) }
            start += TRANSCRIPT_CHUNK_BYTES
        } while (chunk?.size == TRANSCRIPT_CHUNK_BYTES)
        return text.toString("UTF-8")
    }

    @Transaction fun get(id: Long): Transcript? = header(id)?.let(::withPayload)
    fun observe(id: Long): Flow<Transcript?> = observeHeader(id).map { row -> row?.let { get(it.recordId) } }
        .flowOn(Dispatchers.IO)

    private fun withPayload(row: Transcript): Transcript {
        val text = ByteArrayOutputStream()
        val alignment = ByteArrayOutputStream()
        var start = 1 // SQLite substr is one-based; BLOB offsets count bytes, including NUL/UTF-8.
        do {
            val chunk = checkNotNull(payload(row.recordId, start, TRANSCRIPT_CHUNK_BYTES))
            chunk.text?.let { text.write(it) }
            chunk.alignmentJson?.let { alignment.write(it) }
            start += TRANSCRIPT_CHUNK_BYTES
        } while (chunk.text?.size == TRANSCRIPT_CHUNK_BYTES || chunk.alignmentJson?.size == TRANSCRIPT_CHUNK_BYTES)
        return row.copy(text = text.toString("UTF-8"), alignmentJson = alignment.toString("UTF-8"))
    }
    @Query("UPDATE transcripts SET alignmentJson = :json, language = COALESCE(:language, language) WHERE recordId = :id AND state = 'running'")
    fun alignment(id: Long, json: String, language: String? = null): Int
    @Query("SELECT $TRANSCRIPT_HEADER FROM transcripts WHERE state IN ('done', 'document')")
    fun finishedHeaders(): List<Transcript>
    @Transaction fun finished(): List<Transcript> = finishedHeaders().map(::withPayload)
    @Query("UPDATE transcripts SET sidecarPath = :path, previousSidecarPath = :previous, fileError = :error WHERE recordId = :id")
    fun fileState(id: Long, path: String, previous: String, error: String)
    @Query("SELECT $TRANSCRIPT_HEADER FROM transcripts WHERE state IN ('queued', 'running') ORDER BY batch, recordId")
    fun pendingHeaders(): List<Transcript>
    @Transaction fun pending(): List<Transcript> = pendingHeaders().map(::withPayload)
    @Upsert fun save(transcript: Transcript)
    @Update fun update(transcript: Transcript): Int
    @Query("UPDATE transcripts SET state = 'running', text = CASE WHEN sourceHash = :hash AND engineId = :engine THEN text ELSE '' END, completedSamples = CASE WHEN sourceHash = :hash AND engineId = :engine THEN completedSamples ELSE 0 END, progress = CASE WHEN sourceHash = :hash AND engineId = :engine THEN progress ELSE 0 END, alignmentJson = CASE WHEN sourceHash = :hash AND engineId = :engine THEN alignmentJson ELSE '' END, sourceHash = :hash, engineId = :engine, error = '' WHERE recordId = :id AND state = 'queued'")
    fun start(id: Long, hash: String, engine: String = RecognitionModel.bundled.id): Int
    @Query("UPDATE transcripts SET text = :text, completedSamples = :samples, progress = :progress WHERE recordId = :id AND state = 'running'")
    fun checkpoint(id: Long, text: String, samples: Long, progress: Int): Int
    @Query("UPDATE transcripts SET state = 'done', text = :text, progress = 100 WHERE recordId = :id AND state = 'running'")
    fun complete(id: Long, text: String): Int
    @Query("UPDATE transcripts SET state = :state, error = :error WHERE recordId = :id AND state = 'running'")
    fun stop(id: Long, state: String, error: String)
    @Query("UPDATE transcripts SET state = 'failed', error = :error WHERE recordId = :id AND state IN ('queued', 'running')")
    fun fail(id: Long, error: String)
    @Query("UPDATE transcripts SET phase = :phase WHERE recordId = :id AND state IN ('queued', 'running')") fun phase(id: Long, phase: String)
    @Query("UPDATE transcripts SET state = 'failed', error = :error WHERE state = 'queued'") fun failQueued(error: String)
    @Query("UPDATE transcripts SET state = 'queued', phase = 'preparing' WHERE state = 'running'") fun recover()
    @Query("UPDATE transcripts SET state = 'cancelled' WHERE recordId = :id AND state IN ('queued', 'running')") fun cancel(id: Long)
    @Query("UPDATE transcripts SET state = 'cancelled' WHERE state IN ('queued', 'running')") fun cancelAll()
    @Query("UPDATE transcripts SET progress = :progress WHERE recordId = :id AND state = 'running'") fun progress(id: Long, progress: Int)
}

fun aggregateProgress(statuses: Collection<TranscriptStatus>): Float? {
    val active = statuses.filter { it.active }
    if (active.isEmpty()) return null
    val batch = active.maxOf { it.batch }
    val tasks = statuses.filter { it.batch == batch && it.state != Transcript.CANCELLED && it.state != Transcript.DOCUMENT }
    val duration = tasks.sumOf { it.audioDurationMs.coerceAtLeast(1).toDouble() }
    val processed = tasks.sumOf {
        val percent = if (it.state == Transcript.DONE) 100 else it.progress.coerceIn(0, 100)
        it.audioDurationMs.coerceAtLeast(1).toDouble() * percent / 100.0
    }
    return (processed / duration).coerceIn(0.0, 1.0).toFloat()
}
