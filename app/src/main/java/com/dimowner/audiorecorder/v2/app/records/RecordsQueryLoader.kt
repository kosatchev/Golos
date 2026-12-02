package com.dimowner.audiorecorder.v2.app.records

import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilterOptions
import com.dimowner.audiorecorder.v2.data.RecordsDataSource
import com.dimowner.audiorecorder.v2.data.model.Record
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive

data class RecordsLoadState(val query: RecordsQuery = RecordsQuery(), val records: List<Record> = emptyList(),
    val matches: Map<Long, List<com.dimowner.audiorecorder.v2.transcription.LibraryTranscriptMatch>> = emptyMap(),
    val hasMore: Boolean = false, val loading: Boolean = false,
    val deletedCount: Int = 0, val options: RecordsFilterOptions = RecordsFilterOptions(),
    val revision: Long = 0, val requestId: Long = 0, val errorRevision: Long = 0, val error: Exception? = null,
    val resetPlayback: Boolean = false, val showPlayer: Boolean = false, val playerRecord: Record? = null)

/** Query identity covers sorting, all filters and text. Failed pages never advance the cursor. */
class RecordsQueryLoader(private val data: RecordsDataSource, private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher) {
    private val guard = Any()
    private val mutable = MutableStateFlow(RecordsLoadState())
    val state = mutable.asStateFlow()
    private var generation = 0L
    private var page = 0
    private var job: Job? = null
    // Only fields committed while the current read is in flight need an overlay. A later
    // read starts after those commits and must be free to observe external changes too.
    private val pendingFields = mutableMapOf<Long, RecordFields>()

    private data class RecordFields(val flagged: Boolean? = null, val description: String? = null) {
        fun apply(record: Record) = record.copy(isBookmarked = flagged ?: record.isBookmarked,
            description = description ?: record.description)
        fun merge(newer: RecordFields) = RecordFields(newer.flagged ?: flagged, newer.description ?: description)
    }

    fun updateFlag(id: Long, flagged: Boolean) = updateFields(id, RecordFields(flagged = flagged))
    fun updateDescription(id: Long, description: String) = updateFields(id, RecordFields(description = description))

    private fun updateFields(id: Long, fields: RecordFields) = synchronized(guard) {
        val snapshot = mutable.value
        if (snapshot.loading) pendingFields[id] = pendingFields[id]?.merge(fields) ?: fields
        mutable.value = snapshot.copy(
            records = snapshot.records.map { if (it.id == id) fields.apply(it) else it },
            playerRecord = snapshot.playerRecord?.let { if (it.id == id) fields.apply(it) else it },
            revision = snapshot.revision + 1, resetPlayback = false)
    }

    fun recordsRemoved(ids: Set<Long>) = synchronized(guard) {
        if (ids.isEmpty()) return
        generation++
        job?.cancel()
        page = 0
        pendingFields.clear()
        mutable.value = mutable.value.copy(
            records = mutable.value.records.filterNot { it.id in ids },
            playerRecord = mutable.value.playerRecord?.takeUnless { it.id in ids },
            deletedCount = mutable.value.deletedCount.coerceAtLeast(1),
            requestId = generation, loading = false, error = null, resetPlayback = false)
    }

    private suspend fun fetch(query: RecordsQuery, page: Int) = data.getRecords(page,
        DEFAULT_PAGE_SIZE, query.sortOrder, query.filter, query.search, query.searchInTranscripts)

    fun reload(query: RecordsQuery, resetPlayback: Boolean = false, showPlayer: Boolean = false, activeId: Long = -1) {
        val token = synchronized(guard) {
            generation++
            job?.cancel()
            page = 0
            pendingFields.clear()
            mutable.value = mutable.value.copy(query = query, loading = true, error = null, requestId = generation,
                resetPlayback = resetPlayback, showPlayer = showPlayer)
            generation
        }
        start(token) {
            val rows = if (query.searchInTranscripts && query.search.isNotBlank()) {
                val all = mutableListOf<Record>()
                var searchPage = 1
                do {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val batch = fetch(query, searchPage++)
                    // List/search navigation needs metadata, not every recording's waveform.
                    all += batch.map { it.copy(amps = intArrayOf()) }
                } while (batch.size >= DEFAULT_PAGE_SIZE)
                all
            } else fetch(query, 1)
            val matches = searchMatches(rows, query)
            val visibleRows = if (query.searchInTranscripts && query.search.isNotBlank()) rows.filter { !matches[it.id].isNullOrEmpty() } else rows
            // Playback is independent of list filters and pagination. Searching pages for an
            // excluded active ID would read the entire library whenever the screen resumes.
            val playerRecord = if (showPlayer && activeId > 0)
                (rows.find { it.id == activeId } ?: data.getRecord(activeId))?.takeUnless { it.isMovedToRecycle }
                else null
            val deleted = data.getMovedToRecycleRecordsCount()
            val options = data.getFilterOptions()
            synchronized(guard) {
                if (token == generation) {
                    page = 1
                    mutable.value = mutable.value.copy(matches = matches, records = visibleRows.distinctBy { it.id }.map(::applyPendingFields), hasMore = !(query.searchInTranscripts && query.search.isNotBlank()) && rows.size >= DEFAULT_PAGE_SIZE,
                        loading = false, deletedCount = deleted, options = options, revision = mutable.value.revision + 1,
                        playerRecord = playerRecord?.let(::applyPendingFields), resetPlayback = resetPlayback, showPlayer = showPlayer)
                    pendingFields.clear()
                }
            }
        }
    }

    fun nextPage() {
        val request = synchronized(guard) {
            val snapshot = mutable.value
            if (snapshot.loading || !snapshot.hasMore) return
            // A failed first-page refresh has no cursor for the new query. Retry it instead
            // of appending an old page at an offset that may have shifted after a deletion.
            if (page == 0) { reload(snapshot.query); return }
            pendingFields.clear()
            mutable.value = snapshot.copy(loading = true, error = null, resetPlayback = false)
            Triple(generation, page + 1, snapshot.query)
        }
        start(request.first) {
            val batch = fetch(request.third, request.second)
            val matches = searchMatches(batch, request.third)
            synchronized(guard) {
                if (request.first == generation) {
                    page = request.second
                    mutable.value = mutable.value.copy(
                        matches = mutable.value.matches + matches,
                        records = (mutable.value.records + batch.map(::applyPendingFields)).associateBy { it.id }.values.toList(),
                        hasMore = batch.size >= DEFAULT_PAGE_SIZE, loading = false, revision = mutable.value.revision + 1)
                    pendingFields.clear()
                }
            }
        }
    }

    private suspend fun searchMatches(records: List<Record>, query: RecordsQuery): Map<Long, List<com.dimowner.audiorecorder.v2.transcription.LibraryTranscriptMatch>> {
        if (!query.searchInTranscripts || query.search.isBlank()) return emptyMap()
        return records.associate { record ->
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            record.id to data.transcriptMatches(record.id, query.search)
        }
    }

    private fun applyPendingFields(record: Record) = pendingFields[record.id]?.apply(record) ?: record

    private fun start(token: Long, work: suspend () -> Unit) {
        val next = scope.launch(dispatcher) {
            try { work()
            } catch (cancel: CancellationException) { throw cancel
            } catch (error: Exception) {
                synchronized(guard) {
                    if (token == generation) {
                        pendingFields.clear()
                        mutable.value = mutable.value.copy(loading = false,
                            error = error, errorRevision = mutable.value.errorRevision + 1)
                    }
                }
            }
        }
        synchronized(guard) { if (token == generation) job = next else next.cancel() }
    }
    fun cancelPending() = synchronized(guard) {
        generation++
        job?.cancel()
        pendingFields.clear()
        mutable.value = mutable.value.copy(loading = false)
    }
}
