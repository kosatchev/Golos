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
    private class Rejected(val reason: RecordFailure) : IOException()
    private fun editable(id: Long) {
        if (id == prefs.recordedRecordId) throw Rejected(RecordFailure.BUSY)
    }
    private suspend fun perform(action: suspend () -> Boolean): RecordResult<Unit> = try {
        if (action()) RecordResult.Success(Unit) else RecordResult.Failure(RecordFailure.IO)
    } catch (cancel: CancellationException) { throw cancel
    } catch (rejected: Rejected) { RecordResult.Failure(rejected.reason)
    } catch (denied: SecurityException) { RecordResult.Failure(RecordFailure.PERMISSION, denied)
    } catch (error: Exception) {
        RecordResult.Failure(if (error.isOutOfSpace()) RecordFailure.NO_SPACE else RecordFailure.IO, error)
    }

    suspend fun rename(id: Long, name: String): RecordResult<Unit> = perform {
        editable(id)
        if (!SafStorage.validName(name)) throw Rejected(RecordFailure.INVALID_NAME)
        val record = records.getRecord(id) ?: throw Rejected(RecordFailure.NOT_FOUND)
        if (record.name == name) return@perform true
        if (!record.path.startsWith("content://")) {
            val source = File(record.path)
            val target = File(source.parentFile, "$name.${source.extension}")
            if (target != source && target.exists()) throw Rejected(RecordFailure.NAME_CONFLICT)
            if (source.nameWithoutExtension == name) return@perform records.updateRecord(record.copy(name = name))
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
    suspend fun recycleMany(ids: List<Long>) = BatchRecordResult(ids.distinct().associateWith { recycle(it) })
    suspend fun deleteRecycled(): BatchRecordResult = BatchRecordResult(
        records.getMovedToRecycleRecords().associate { it.id to delete(it.id) })
    // Boolean/count adapters keep screen presentation code stable during the migration.
    suspend fun updateRecordDescription(id: Long, text: String, embedded: Boolean) = description(id, text, embedded).isSuccess
    suspend fun moveRecordToRecycle(id: Long) = recycle(id).isSuccess
    suspend fun restoreRecordFromRecycle(id: Long) = restore(id).isSuccess
    suspend fun deleteRecordAndFileForever(id: Long) = delete(id).isSuccess
    suspend fun moveRecordsToRecycle(ids: List<Long>) = recycleMany(ids).successCount
    suspend fun clearRecycle() = deleteRecycled().allSucceeded

}
