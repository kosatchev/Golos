package com.dimowner.audiorecorder.v2.transcription

import androidx.room.*
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import kotlinx.coroutines.flow.Flow

/** A separate durable request leaves the ready transcript untouched until one final commit. */
@Entity(tableName = "transcript_fragment_jobs", foreignKeys = [ForeignKey(
    entity = RecordEntity::class, parentColumns = ["id"], childColumns = ["recordId"], onDelete = ForeignKey.CASCADE)])
data class TranscriptFragmentJob(
    @PrimaryKey val recordId: Long,
    val requestId: String,
    val sourceHash: String,
    val sourceAdded: Long,
    val sourceDurationMs: Long,
    val rangesJson: String,
    val textRevision: String,
    val state: String = Transcript.QUEUED,
    val progress: Int = 0,
    val audioDurationMs: Long,
    val batch: Long,
    val error: String = "",
)

@Dao
interface TranscriptFragmentDao {
    @Query("SELECT * FROM transcript_fragment_jobs") fun observe(): Flow<List<TranscriptFragmentJob>>
    @Query("SELECT * FROM transcript_fragment_jobs WHERE recordId = :id") fun get(id: Long): TranscriptFragmentJob?
    @Query("SELECT * FROM transcript_fragment_jobs WHERE state IN ('queued', 'running') ORDER BY batch, recordId")
    fun pending(): List<TranscriptFragmentJob>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun save(job: TranscriptFragmentJob)
    @Query("DELETE FROM transcript_fragment_jobs WHERE recordId = :id AND state NOT IN ('queued', 'running')") fun clearFinished(id: Long)
    @Query("UPDATE transcript_fragment_jobs SET state = 'queued', progress = 0 WHERE state = 'running'") fun recover()
    @Query("UPDATE transcript_fragment_jobs SET state = 'running', progress = 0 WHERE recordId = :id AND requestId = :request AND state = 'queued'")
    fun start(id: Long, request: String): Int
    @Query("UPDATE transcript_fragment_jobs SET progress = :progress WHERE recordId = :id AND requestId = :request AND state = 'running'")
    fun progress(id: Long, request: String, progress: Int): Int
    @Query("UPDATE transcript_fragment_jobs SET state = :state, error = :error, progress = :progress WHERE recordId = :id AND requestId = :request AND state IN ('queued', 'running')")
    fun finish(id: Long, request: String, state: String, error: String = "", progress: Int = 0): Int
    @Query("UPDATE transcript_fragment_jobs SET state = 'cancelled', error = '' WHERE recordId = :id AND state IN ('queued', 'running')") fun cancel(id: Long)
    @Query("UPDATE transcript_fragment_jobs SET state = 'cancelled', error = '' WHERE state IN ('queued', 'running')") fun cancelAll()
}
