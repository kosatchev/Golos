package com.dimowner.audiorecorder.v2.app.records

import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilter
import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilterOptions
import com.dimowner.audiorecorder.v2.data.RecordsDataSource
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.data.model.SortOrder
import io.mockk.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecordsQueryLoaderTest {
    private val data = mockk<RecordsDataSource>()
    private fun row(id: Long) = Record(id, "row$id", 1000, 0, 0, Long.MAX_VALUE,
        "/row$id.wav", "wav", 10, 8000, 1, 128000, false, true, false, intArrayOf(), "")
    init {
        coEvery { data.getMovedToRecycleRecordsCount() } returns 0
        coEvery { data.getFilterOptions() } returns RecordsFilterOptions()
    }
    @Test fun anOldUncancellableResponseCannotReplaceDifferentFiltersWithTheSameSearch() = runTest {
        val old = CompletableDeferred<List<Record>>()
        coEvery { data.getRecords(any(), any(), any(), any(), any()) } coAnswers {
            if (arg<SortOrder>(2) == SortOrder.NameAsc) withContext(NonCancellable) { old.await() }
            else listOf(row(2))
        }
        val loader = RecordsQueryLoader(data, backgroundScope, StandardTestDispatcher(testScheduler))
        loader.reload(RecordsQuery(SortOrder.NameAsc, RecordsFilter(formats = setOf("wav")), "same"))
        runCurrent()
        loader.reload(RecordsQuery(SortOrder.NameDesc, RecordsFilter(bookmarkedOnly = true), "same"))
        runCurrent()
        assertEquals(listOf(2L), loader.state.value.records.map { it.id })
        old.complete(listOf(row(1))); runCurrent()
        assertEquals(listOf(2L), loader.state.value.records.map { it.id })
        assertEquals(SortOrder.NameDesc, loader.state.value.query.sortOrder)
    }
    @Test fun aFailedPageIsRetriedWithoutSkippingOrDuplicatingRecords() = runTest {
        val pages = mutableListOf<Int>()
        var failed = false
        coEvery { data.getRecords(any(), any(), any(), any(), any()) } coAnswers {
            val page = firstArg<Int>(); pages += page
            if (page == 1) (1L..50L).map(::row)
            else if (!failed) { failed = true; throw IOException("temporary") }
            else listOf(row(50), row(51))
        }
        val loader = RecordsQueryLoader(data, backgroundScope, StandardTestDispatcher(testScheduler))
        loader.reload(RecordsQuery()); runCurrent()
        loader.nextPage(); runCurrent()
        assertFalse(loader.state.value.loading)
        assertNotNull(loader.state.value.error)
        loader.nextPage(); runCurrent()
        assertEquals(listOf(1, 2, 2), pages)
        assertEquals(51, loader.state.value.records.size)
        assertEquals(51, loader.state.value.records.map { it.id }.distinct().size)
    }
}
