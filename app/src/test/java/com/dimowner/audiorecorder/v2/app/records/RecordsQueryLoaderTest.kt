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

    @Test fun aPlayerExcludedByTheFilterDoesNotExpandTheInitialPage() = runTest {
        val pages = mutableListOf<Int>()
        coEvery { data.getRecords(any(), any(), any(), any(), any()) } answers {
            val page = firstArg<Int>(); pages += page
            (0 until DEFAULT_PAGE_SIZE).map { row((page - 1L) * DEFAULT_PAGE_SIZE + it + 1) }
        }
        coEvery { data.getRecord(9000) } returns row(9000)
        val loader = RecordsQueryLoader(data, backgroundScope, StandardTestDispatcher(testScheduler))
        loader.reload(RecordsQuery(filter = RecordsFilter(bookmarkedOnly = true)), resetPlayback = true,
            showPlayer = true, activeId = 9000)
        runCurrent()
        assertEquals(listOf(1), pages)
        assertEquals(DEFAULT_PAGE_SIZE, loader.state.value.records.size)
        assertEquals(9000L, loader.state.value.playerRecord?.id)
        assertTrue(loader.state.value.hasMore)
        loader.nextPage(); runCurrent()
        assertEquals(listOf(1, 2), pages)
        assertEquals(2 * DEFAULT_PAGE_SIZE, loader.state.value.records.size)
        coVerify(exactly = 1) { data.getRecord(9000) }
    }

    @Test fun anActiveRecordInTheFirstPageNeedsNoAdditionalLookup() = runTest {
        coEvery { data.getRecords(any(), any(), any(), any(), any()) } returns listOf(row(1))
        val loader = RecordsQueryLoader(data, backgroundScope, StandardTestDispatcher(testScheduler))
        loader.reload(RecordsQuery(), resetPlayback = true, showPlayer = true, activeId = 1)
        runCurrent()
        assertEquals(1L, loader.state.value.playerRecord?.id)
        coVerify(exactly = 0) { data.getRecord(any()) }
    }

    @Test fun anOldPlayerLookupCannotReplaceTheNewQueryOrItsPlayer() = runTest {
        val old = CompletableDeferred<Record?>()
        coEvery { data.getRecords(any(), any(), any(), any(), any()) } returns listOf(row(1))
        coEvery { data.getRecord(90) } coAnswers { withContext(NonCancellable) { old.await() } }
        coEvery { data.getRecord(91) } returns row(91)
        val loader = RecordsQueryLoader(data, backgroundScope, StandardTestDispatcher(testScheduler))
        loader.reload(RecordsQuery(search = "old"), showPlayer = true, activeId = 90); runCurrent()
        loader.reload(RecordsQuery(search = "new"), showPlayer = true, activeId = 91); runCurrent()
        old.complete(row(90)); runCurrent()
        assertEquals("new", loader.state.value.query.search)
        assertEquals(91L, loader.state.value.playerRecord?.id)
    }

    @Test fun aRecycledPlayerIsNotRestoredOutsideThePage() = runTest {
        coEvery { data.getRecords(any(), any(), any(), any(), any()) } returns listOf(row(1))
        coEvery { data.getRecord(90) } returns row(90).copy(isMovedToRecycle = true)
        val loader = RecordsQueryLoader(data, backgroundScope, StandardTestDispatcher(testScheduler))
        loader.reload(RecordsQuery(), showPlayer = true, activeId = 90); runCurrent()
        assertNull(loader.state.value.playerRecord)
    }

    @Test fun committedFieldsSurviveAnOlderReloadAndDoNotMaskAFutureRead() = runTest {
        val result = CompletableDeferred<List<Record>>()
        coEvery { data.getRecords(any(), any(), any(), any(), any()) } coAnswers { result.await() }
        val loader = RecordsQueryLoader(data, backgroundScope, StandardTestDispatcher(testScheduler))
        loader.reload(RecordsQuery(), resetPlayback = true, showPlayer = true, activeId = 1); runCurrent()
        loader.updateFlag(1, true)
        loader.updateDescription(1, "new note")
        loader.updateFlag(1, false)
        loader.updateDescription(1, "")
        result.complete(listOf(row(1).copy(isBookmarked = true, description = "old note"))); runCurrent()
        assertFalse(loader.state.value.records.single().isBookmarked)
        assertEquals("", loader.state.value.records.single().description)
        assertFalse(requireNotNull(loader.state.value.playerRecord).isBookmarked)
        assertEquals("", loader.state.value.playerRecord?.description)
        assertTrue(loader.state.value.resetPlayback)
        coEvery { data.getRecords(any(), any(), any(), any(), any()) } returns listOf(row(1).copy(isBookmarked = true, description = "external note"))
        loader.reload(RecordsQuery()); runCurrent()
        assertTrue(loader.state.value.records.single().isBookmarked)
        assertEquals("external note", loader.state.value.records.single().description)
    }

    @Test fun pendingPageCannotOverwriteCommittedFieldsInAnOverlappingRow() = runTest {
        val result = CompletableDeferred<List<Record>>()
        coEvery { data.getRecords(1, any(), any(), any(), any()) } returns (1L..50L).map(::row)
        coEvery { data.getRecords(2, any(), any(), any(), any()) } coAnswers { result.await() }
        val loader = RecordsQueryLoader(data, backgroundScope, StandardTestDispatcher(testScheduler))
        loader.reload(RecordsQuery()); runCurrent()
        loader.nextPage(); runCurrent()
        loader.updateFlag(50, true)
        loader.updateDescription(50, "new note")
        result.complete(listOf(row(50), row(51))); runCurrent()
        val record = loader.state.value.records.single { it.id == 50L }
        assertTrue(record.isBookmarked)
        assertEquals("new note", record.description)
        assertEquals(51, loader.state.value.records.size)
        assertFalse(loader.state.value.resetPlayback)
    }

    @Test fun deletionRejectsAnOlderUncancellablePageAndRestartsAtTheFirstPage() = runTest {
        val result = CompletableDeferred<List<Record>>()
        coEvery { data.getRecords(1, any(), any(), any(), any()) } returns (1L..50L).map(::row)
        coEvery { data.getRecords(2, any(), any(), any(), any()) } coAnswers { withContext(NonCancellable) { result.await() } }
        val loader = RecordsQueryLoader(data, backgroundScope, StandardTestDispatcher(testScheduler))
        loader.reload(RecordsQuery()); runCurrent()
        loader.nextPage(); runCurrent()
        coEvery { data.getRecords(1, any(), any(), any(), any()) } returns (2L..51L).map(::row)
        coEvery { data.getMovedToRecycleRecordsCount() } returns 1
        loader.recordsRemoved(setOf(1))
        loader.reload(RecordsQuery()); runCurrent()
        result.complete(listOf(row(1), row(52))); runCurrent()
        assertEquals((2L..51L).toList(), loader.state.value.records.map { it.id })
        assertEquals(1, loader.state.value.deletedCount)
        coEvery { data.getRecords(2, any(), any(), any(), any()) } returns (52L..60L).map(::row)
        loader.nextPage(); runCurrent()
        assertEquals((2L..60L).toList(), loader.state.value.records.map { it.id })
    }

    @Test fun aFailedDeletionRefreshRetriesPageOneWithoutReusingTheOldOffset() = runTest {
        val pages = mutableListOf<Int>()
        var removed = false
        var failed = false
        coEvery { data.getRecords(any(), any(), any(), any(), any()) } coAnswers {
            val page = firstArg<Int>(); pages += page
            when {
                !removed -> (1L..50L).map(::row)
                !failed -> { failed = true; throw IOException("temporary") }
                page == 1 -> (2L..51L).map(::row)
                else -> (52L..60L).map(::row)
            }
        }
        val loader = RecordsQueryLoader(data, backgroundScope, StandardTestDispatcher(testScheduler))
        loader.reload(RecordsQuery()); runCurrent()
        removed = true
        loader.recordsRemoved(setOf(1))
        loader.reload(RecordsQuery()); runCurrent()
        loader.updateFlag(2, true)
        assertFalse(loader.state.value.records.any { it.id == 1L })
        assertTrue(loader.state.value.deletedCount > 0)
        coEvery { data.getMovedToRecycleRecordsCount() } returns 1
        loader.nextPage(); runCurrent()
        assertEquals((2L..51L).toList(), loader.state.value.records.map { it.id })
        loader.nextPage(); runCurrent()
        assertEquals(listOf(1, 1, 1, 2), pages)
        assertEquals((2L..60L).toList(), loader.state.value.records.map { it.id })
    }

    @Test fun cancellingAMutationInvalidatesTheCursorWithoutStartingAnotherRead() = runTest {
        coEvery { data.getRecords(1, any(), any(), any(), any()) } returns (1L..50L).map(::row)
        val loader = RecordsQueryLoader(data, backgroundScope, StandardTestDispatcher(testScheduler))
        loader.reload(RecordsQuery()); runCurrent()
        loader.recordsRemoved(setOf(1)); runCurrent()
        coVerify(exactly = 1) { data.getRecords(any(), any(), any(), any(), any()) }
        assertEquals((2L..50L).toList(), loader.state.value.records.map { it.id })
        assertFalse(loader.state.value.loading)
        coEvery { data.getRecords(1, any(), any(), any(), any()) } returns (2L..51L).map(::row)
        coEvery { data.getMovedToRecycleRecordsCount() } returns 1
        loader.nextPage(); runCurrent()
        assertEquals((2L..51L).toList(), loader.state.value.records.map { it.id })
        coVerify(exactly = 0) { data.getRecords(2, any(), any(), any(), any()) }
    }
}
