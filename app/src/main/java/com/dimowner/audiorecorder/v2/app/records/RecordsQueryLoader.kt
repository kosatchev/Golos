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

data class RecordsLoadState(val query: RecordsQuery = RecordsQuery(), val records: List<Record> = emptyList(),
    val hasMore: Boolean = false, val loading: Boolean = false,
    val deletedCount: Int = 0, val options: RecordsFilterOptions = RecordsFilterOptions(),
    val revision: Long = 0, val requestId: Long = 0, val errorRevision: Long = 0, val error: Exception? = null,
    val resetPlayback: Boolean = false, val showPlayer: Boolean = false)

/** Query identity covers sorting, all filters and text. Failed pages never advance the cursor. */
class RecordsQueryLoader(private val data: RecordsDataSource, private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher) {
    private val guard = Any()
    private val mutable = MutableStateFlow(RecordsLoadState())
    val state = mutable.asStateFlow()
    private var generation = 0L
    private var page = 0
    private var job: Job? = null

    private suspend fun fetch(query: RecordsQuery, page: Int) = data.getRecords(page,
        DEFAULT_PAGE_SIZE, query.sortOrder, query.filter, query.search)

    fun reload(query: RecordsQuery, resetPlayback: Boolean = false, showPlayer: Boolean = false, activeId: Long = -1) {
        val token = synchronized(guard) {
            generation++
            job?.cancel()
            mutable.value = mutable.value.copy(query = query, loading = true, error = null, requestId = generation,
                resetPlayback = resetPlayback, showPlayer = showPlayer)
            generation
        }
        start(token) {
            val rows = mutableListOf<Record>()
            var loadedPage = 0
            var hasMore: Boolean
            do {
                val batch = fetch(query, ++loadedPage)
                rows.addAll(batch)
                hasMore = batch.size >= DEFAULT_PAGE_SIZE
            } while (showPlayer && activeId > 0 && rows.none { it.id == activeId } && hasMore)
            val deleted = data.getMovedToRecycleRecordsCount()
            val options = data.getFilterOptions()
            synchronized(guard) {
                if (token == generation) {
                    page = loadedPage
                    mutable.value = mutable.value.copy(records = rows.distinctBy { it.id }, hasMore = hasMore,
                        loading = false, deletedCount = deleted, options = options, revision = mutable.value.revision + 1)
                }
            }
        }
    }

    fun nextPage() {
        val request = synchronized(guard) {
            val snapshot = mutable.value
            if (snapshot.loading || !snapshot.hasMore) return
            mutable.value = snapshot.copy(loading = true, error = null, resetPlayback = false)
            Triple(generation, page + 1, snapshot.query)
        }
        start(request.first) {
            val batch = fetch(request.third, request.second)
            synchronized(guard) {
                if (request.first == generation) {
                    page = request.second
                    mutable.value = mutable.value.copy(
                        records = (mutable.value.records + batch).associateBy { it.id }.values.toList(),
                        hasMore = batch.size >= DEFAULT_PAGE_SIZE, loading = false, revision = mutable.value.revision + 1)
                }
            }
        }
    }

    private fun start(token: Long, work: suspend () -> Unit) {
        val next = scope.launch(dispatcher) {
            try { work()
            } catch (cancel: CancellationException) { throw cancel
            } catch (error: Exception) {
                synchronized(guard) {
                    if (token == generation) mutable.value = mutable.value.copy(loading = false,
                        error = error, errorRevision = mutable.value.errorRevision + 1)
                }
            }
        }
        synchronized(guard) { if (token == generation) job = next else next.cancel() }
    }
    fun cancelPending() = synchronized(guard) {
        generation++
        job?.cancel()
        mutable.value = mutable.value.copy(loading = false)
    }
}
