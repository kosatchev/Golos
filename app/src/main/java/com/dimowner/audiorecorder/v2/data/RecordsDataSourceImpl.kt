/*
* Copyright 2024 Dmytro Ponomarenko
*
* Licensed under the Apache License, Version 2.0 (the "License");
* you may not use this file except in compliance with the License.
* You may obtain a copy of the License at
*
*     http://www.apache.org/licenses/LICENSE-2.0
*
* Unless required by applicable law or agreed to in writing, software
* distributed under the License is distributed on an "AS IS" BASIS,
* WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
* See the License for the specific language governing permissions and
* limitations under the License.
*/

package com.dimowner.audiorecorder.v2.data

import androidx.sqlite.db.SimpleSQLiteQuery
import com.dimowner.audiorecorder.AppConstantsV2.RECORD_DESCRIPTION_MAX_LENGTH
import com.dimowner.audiorecorder.audio.AudioDecoder
import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilter
import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilterOptions
import com.dimowner.audiorecorder.v2.audio.AacFrameIndex
import com.dimowner.audiorecorder.v2.audio.BrokenRecordRestorer
import com.dimowner.audiorecorder.v2.audio.writeCommentTag
import com.dimowner.audiorecorder.v2.data.extensions.toRecordsSortColumnName
import com.dimowner.audiorecorder.v2.data.extensions.toSqlSortOrder
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.data.model.SortOrder
import com.dimowner.audiorecorder.v2.data.model.convertToRecordingFormat
import com.dimowner.audiorecorder.v2.data.room.RecordDao
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@SuppressWarnings("TooGenericExceptionCaught")
@Singleton
class RecordsDataSourceImpl @Inject internal constructor(
    private val prefs: PrefsV2,
    private val recordDao: RecordDao,
    private val fileDataSource: FileDataSource,
    private val brokenRecordRestorer: BrokenRecordRestorer,
    private val library: com.dimowner.audiorecorder.v2.library.LibraryRepository,
) : RecordsDataSource {

    override suspend fun getRecord(id: Long): Record? {
        return if (id >= 0) {
            recordDao.getRecordById(id)?.toRecord()
        } else {
            null
        }
    }

    override suspend fun getRecords(ids: List<Long>): List<Record> {
        val validIds = ids.filter { it >= 0 }
        return if (validIds.isNotEmpty()) {
            recordDao.getRecordsByIds(ids).map{ it.toRecord() }
        } else {
            emptyList()
        }
    }

    override suspend fun getActiveRecord(): Record? {
        val id = prefs.activeRecordId
        return if (id >= 0) {
            recordDao.getRecordById(id)?.toRecord()
        } else {
            null
        }
    }

    override suspend fun getAllRecords(): List<Record> {
        return recordDao.getAllRecords().map { it.toRecord() }
    }

    override suspend fun getMovedToRecycleRecords(): List<Record> {
        return recordDao.getMovedToRecycleRecords().map { it.toRecord() }
    }

    override suspend fun getMovedToRecycleRecords(page: Int, pageSize: Int): List<Record> {
        return recordDao.getMovedToRecycleRecordsByPage(pageSize, (page - 1) * pageSize).map { it.toRecord() }
    }

    override suspend fun getMovedToRecycleRecordsCount(): Int {
        return recordDao.getMovedToRecycleRecordsCount()
    }

    override suspend fun getRecords(
        page: Int,
        pageSize: Int,
        sortOrder: SortOrder,
        filter: RecordsFilter,
        searchQuery: String,
    ): List<Record> {
        val args = mutableListOf<Any>()
        val sb = StringBuilder()
        sb.append("SELECT * FROM records")
        sb.append(" WHERE isMovedToRecycle = 0")
        if (filter.folderUri != null) {
            if (filter.folderUri.isEmpty()) {
                sb.append(" AND id NOT IN (SELECT recordId FROM library_entries)")
            } else {
                sb.append(" AND id IN (SELECT recordId FROM library_entries WHERE folderUri = ?)")
                args.add(filter.folderUri)
            }
        }
        if (filter.pendingOnly) {
            sb.append(" AND id IN (SELECT recordId FROM library_entries WHERE state != 'ready' OR sourcePath != '' OR error != '')")
        }
        if (filter.bookmarkedOnly) {
            sb.append(" AND isBookmarked = 1")
        }
        appendSearchClause(sb, args, searchQuery)
        appendInClause(sb, args, "format", filter.formats)
        appendInClause(sb, args, "sampleRate", filter.sampleRates)
        appendInClause(sb, args, "channelCount", filter.channelCounts)
        appendInClause(sb, args, "bitrate", filter.bitrates)
        sb.append(" ORDER BY ${sortOrder.toRecordsSortColumnName()} ${sortOrder.toSqlSortOrder()}")
        sb.append(" LIMIT $pageSize")
        sb.append(" OFFSET " + ((page - 1) * pageSize))
        return recordDao.getRecordsRewQuery(SimpleSQLiteQuery(sb.toString(), args.toTypedArray()))
            .map { it.toRecord() }
    }

    /**
     * Appends an `AND (name LIKE ? OR description LIKE ?)` clause matching [query] anywhere in
     * either column. Blank queries are ignored. SQLite's LIKE is case-insensitive for ASCII,
     * which is what the records list needs. The wildcards `%` and `_` (and the escape
     * character itself) are escaped so a user typing them searches for the literal character
     * instead of matching everything.
     */
    private fun appendSearchClause(
        sb: StringBuilder,
        args: MutableList<Any>,
        query: String,
    ) {
        if (query.isBlank()) return
        val escaped = query.trim()
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")
        val pattern = "%$escaped%"
        sb.append(" AND (name LIKE ? ESCAPE '\\' OR description LIKE ? ESCAPE '\\')")
        args.add(pattern)
        args.add(pattern)
    }

    /**
     * Appends an `AND column IN (?, ?, ...)` clause for the given [values], adding the bound
     * arguments to [args]. Empty value sets are ignored so the column is not filtered.
     */
    private fun appendInClause(
        sb: StringBuilder,
        args: MutableList<Any>,
        column: String,
        values: Collection<Any>
    ) {
        if (values.isEmpty()) return
        val placeholders = values.joinToString(separator = ", ") { "?" }
        sb.append(" AND $column IN ($placeholders)")
        args.addAll(values)
    }

    override suspend fun getFilterOptions(): RecordsFilterOptions {
        return RecordsFilterOptions(
            formats = recordDao.getDistinctFormats(),
            sampleRates = recordDao.getDistinctSampleRates(),
            channelCounts = recordDao.getDistinctChannelCounts(),
            bitrates = recordDao.getDistinctBitrates(),
        )
    }

    override suspend fun insertRecord(record: Record): Long {
        return recordDao.insertRecord(record.toRecordEntity())
    }

    override suspend fun updateRecord(record: Record): Boolean {
        return library.updateRecord(record.toRecordEntity())
    }

    override suspend fun updateRecords(records: List<Record>): Int {
        return records.count { library.updateRecord(it.toRecordEntity()) }
    }

    override suspend fun renameRecord(record: Record, newName: String): Boolean = library.renameRecord(record.id, newName)

    override suspend fun updateRecordDescription(recordId: Long, description: String, writeToFile: Boolean): Boolean =
        library.saveDescription(recordId, description.take(RECORD_DESCRIPTION_MAX_LENGTH), writeToFile)

    override suspend fun getRecordsCount(): Int {
        return recordDao.getRecordsCount()
    }

    override suspend fun getRecordTotalDuration(): Long {
        return recordDao.getRecordTotalDuration()
    }

    override suspend fun deleteRecordAndFileForever(id: Long): Boolean = library.deleteRecord(id)
    override suspend fun moveRecordToRecycle(id: Long): Boolean = library.setRecycled(listOf(id), true) == 1
    override suspend fun moveRecordsToRecycle(ids: List<Long>): Int = library.setRecycled(ids.distinct(), true)
    override suspend fun restoreRecordFromRecycle(id: Long): Boolean = library.setRecycled(listOf(id), false) == 1
    override suspend fun clearRecycle(): Boolean {
        val records = getMovedToRecycleRecords()
        var success = true
        for (record in records) if (!library.deleteRecord(record.id)) success = false
        return success
    }

    override suspend fun deleteLostRecord(id: Long): Boolean {
        return try {
            // For lost records, the file doesn't exist, so we only need to delete from DB
            recordDao.deleteRecordById(id)
            if (prefs.activeRecordId == id) {
                prefs.activeRecordId = -1
            }
            true
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
        } catch (e: Exception) {
            Timber.e(e)
            false
        }
    }

    override suspend fun getBrokenRecords(): List<Record> {
        return try {
            recordDao.getBrokenRecords()
                .map { it.toRecord() }
                .filter { record ->
                    // Only include records whose file exists on disk with non-zero size.
                    // If the file doesn't exist or is empty, the record data is truly lost.
                    val file = File(record.path)
                    file.exists() && file.length() > 0
                }
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
        } catch (e: Exception) {
            Timber.e(e, "Failed to get broken records")
            emptyList()
        }
    }

    override suspend fun restoreBrokenRecord(recordId: Long): Boolean {
        return try {
            val record = recordDao.getRecordById(recordId)?.toRecord() ?: return false
            val file = File(record.path)
            if (!file.exists() || file.length() == 0L) {
                Timber.e("Cannot restore broken record: file does not exist or is empty: ${record.path}")
                return false
            }

            // Attempt to restore the file
            val restoreResult = brokenRecordRestorer.restoreFile(
                filePath = record.path,
                sampleRate = record.sampleRate,
                channelCount = record.channelCount,
            )

            when (restoreResult) {
                is BrokenRecordRestorer.RestoreResult.Success,
                is BrokenRecordRestorer.RestoreResult.AlreadyReadable -> {
                    // File is now readable — read its metadata
                    val info = AudioDecoder.readRecordInfo(file)
                    val updatedRecord = record.copy(
                        durationMills = if (info.duration >= 0) info.duration / 1000 else 0,
                        format = info.format,
                        size = info.size,
                        sampleRate = if (info.sampleRate > 0) info.sampleRate else record.sampleRate,
                        channelCount = if (info.channelCount > 0) info.channelCount else record.channelCount,
                        bitrate = when {
                            info.format.convertToRecordingFormat()?.hasBitrate != true -> 0
                            info.bitrate > 0 -> info.bitrate
                            else -> record.bitrate
                        },
                    )
                    val success = recordDao.updateRecord(updatedRecord.toRecordEntity()) == 1
                    if (success) {
                        Timber.d("Broken record restored successfully: id=$recordId, duration=${updatedRecord.durationMills}ms")
                    }
                    success
                }
                is BrokenRecordRestorer.RestoreResult.Failed -> {
                    Timber.e("Failed to restore broken record: id=$recordId, error=${restoreResult.error}")
                    false
                }
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
        } catch (e: Exception) {
            Timber.e(e, "Failed to restore broken record: id=$recordId")
            false
        }
    }
}
