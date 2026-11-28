package com.dimowner.audiorecorder.v2.editing

import androidx.room.*
import com.dimowner.audiorecorder.v2.data.room.RecordEntity

@Entity(tableName = "edit_origins", foreignKeys = [ForeignKey(entity = RecordEntity::class,
    parentColumns = ["id"], childColumns = ["recordId"], onDelete = ForeignKey.CASCADE)])
data class EditOrigin(@PrimaryKey val recordId: Long, val audio: String, val text: String, val metadata: String)

@Entity(tableName = "edit_jobs")
data class EditJob(@PrimaryKey val id: String, val payload: String)

@Dao
interface EditDao {
    @Query("SELECT * FROM edit_origins WHERE recordId = :id") fun origin(id: Long): EditOrigin?
    @Query("SELECT * FROM edit_origins") fun origins(): List<EditOrigin>
    @Upsert fun save(origin: EditOrigin)
    @Upsert fun save(job: EditJob)
    @Query("SELECT * FROM edit_jobs") fun jobs(): List<EditJob>
    @Query("DELETE FROM edit_jobs WHERE id = :id") fun deleteJob(id: String)
}

enum class AudioEditAction { SPLIT, DELETE_BEFORE, DELETE_AFTER, RESTORE, KEEP_RANGE }

data class AudioRange(val start: Long, val end: Long)
fun editRanges(action: AudioEditAction, at: Long, duration: Long, end: Long = duration, start: Long = 0): List<AudioRange> {
    require(duration > 0 && at in 0..duration)
    if (action == AudioEditAction.RESTORE) return listOf(AudioRange(0, duration))
    if (action == AudioEditAction.KEEP_RANGE) {
        require(end in 1..duration && at < end) { "Selection must be a non-empty range inside the recording" }
        return listOf(AudioRange(at, end))
    }
    require(at > 0 && at < duration) { "Cut must be inside the recording" }
    return when (action) {
        AudioEditAction.SPLIT -> {
            require(start >= 0 && start < at && at < end && end <= duration)
            listOf(AudioRange(start, at), AudioRange(at, end))
        }
        AudioEditAction.DELETE_BEFORE -> listOf(AudioRange(at, duration))
        AudioEditAction.DELETE_AFTER -> listOf(AudioRange(0, at))
        AudioEditAction.RESTORE -> error("Unreachable")
        AudioEditAction.KEEP_RANGE -> error("Unreachable")
    }
}
