package com.dimowner.audiorecorder.v2.data

import com.dimowner.audiorecorder.AppConstantsV2.RECORD_DESCRIPTION_MAX_LENGTH
import com.dimowner.audiorecorder.v2.audio.isOutOfSpace
import com.dimowner.audiorecorder.v2.library.SafStorage
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

enum class RecordFailure { NOT_FOUND, INVALID_NAME, NAME_CONFLICT, PERMISSION, NO_SPACE, SOURCE_CHANGED, BUSY, IO }

class BatchRecordCancelled(val completed: BatchRecordResult, val unfinishedIds: List<Long>, cause: kotlinx.coroutines.CancellationException) : kotlinx.coroutines.CancellationException("Batch cancelled") { init { initCause(cause) } }

class RecordOperationRejected(val reason: RecordFailure) : IOException(reason.name)

sealed interface RecordResult<out T> {
    data class Success<T>(val value: T) : RecordResult<T>
    data class Failure(val reason: RecordFailure, val cause: Exception? = null) : RecordResult<Nothing>
    val isSuccess: Boolean get() = this is Success
}

data class BatchRecordResult(val results: Map<Long, RecordResult<Unit>>) {
    val successCount get() = results.values.count { it.isSuccess }
    val allSucceeded get() = results.values.all { it.isSuccess }
}

/** Shared mutation rules. The data source/library retain ownership of storage transactions. */
@Singleton
class RecordOperations @Inject constructor(private val records: RecordsDataSource, private val prefs: PrefsV2) {
    private fun editable(id: Long) {
        if (id == prefs.recordedRecordId) throw RecordOperationRejected(RecordFailure.BUSY)
    }
    private suspend fun perform(action: suspend () -> Boolean): RecordResult<Unit> = try {
        if (action()) RecordResult.Success(Unit) else RecordResult.Failure(RecordFailure.IO)
    } catch (cancel: CancellationException) { throw cancel
    } catch (rejected: RecordOperationRejected) { RecordResult.Failure(rejected.reason)
    } catch (conflict: com.dimowner.audiorecorder.v2.transcription.TranscriptFileConflict) { RecordResult.Failure(RecordFailure.NAME_CONFLICT, conflict)
    } catch (denied: SecurityException) { RecordResult.Failure(RecordFailure.PERMISSION, denied)
    } catch (error: Exception) {
        RecordResult.Failure(if (error.isOutOfSpace()) RecordFailure.NO_SPACE else RecordFailure.IO, error)
    }

    suspend fun rename(id: Long, name: String): RecordResult<Unit> = perform {
        editable(id)
        if (!SafStorage.validName(name)) throw RecordOperationRejected(RecordFailure.INVALID_NAME)
        val record = records.getRecord(id) ?: throw RecordOperationRejected(RecordFailure.NOT_FOUND)
        if (record.name == name) return@perform true
        if (!record.path.startsWith("content://")) {
            val source = File(record.path)
            val target = File(source.parentFile, "$name.${source.extension}")
            if (target != source && target.exists()) throw RecordOperationRejected(RecordFailure.NAME_CONFLICT)
        }
        records.renameRecord(record, name)
    }
    suspend fun description(id: Long, text: String, embedded: Boolean): RecordResult<Unit> = perform {
        editable(id)
        records.updateRecordDescription(id, text.take(RECORD_DESCRIPTION_MAX_LENGTH), embedded)
    }
    suspend fun recycle(id: Long): RecordResult<Unit> = perform { editable(id); records.moveRecordToRecycle(id) }
    suspend fun restore(id: Long): RecordResult<Unit> = perform { editable(id); records.restoreRecordFromRecycle(id) }
    suspend fun delete(id: Long): RecordResult<Unit> = perform { editable(id); records.deleteRecordAndFileForever(id) }
    private suspend fun batch(ids: List<Long>, action: suspend (Long) -> RecordResult<Unit>): BatchRecordResult {
        val distinct = ids.distinct()
        val completed = linkedMapOf<Long, RecordResult<Unit>>()
        try { for (id in distinct) completed[id] = action(id) }
        catch (cancel: kotlinx.coroutines.CancellationException) {
            throw BatchRecordCancelled(BatchRecordResult(completed.toMap()), distinct.filterNot(completed::containsKey), cancel)
        }
        return BatchRecordResult(completed)
    }
    suspend fun recycleMany(ids: List<Long>) = batch(ids, ::recycle)
    suspend fun deleteRecycled(): BatchRecordResult {
        val trash = records.getMovedToRecycleRecords().associateBy { it.id }
        return batch(trash.keys.toList()) { id -> perform {
            editable(id)
            records.deleteRecycledRecord(id, trash.getValue(id).removed)
        } }
    }
}
