package com.dimowner.audiorecorder.v2.app.deleted

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.app.records.DEFAULT_PAGE_SIZE
import com.dimowner.audiorecorder.v2.data.*
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import io.mockk.*
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DeletedRecordsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val data = mockk<RecordsDataSource>()
    private val operations = mockk<RecordOperations>()
    private val rows = (1..DEFAULT_PAGE_SIZE * 2 + 5).map { id ->
        RecordEntity(id = id.toLong(), name = "record $id", duration = 1000, created = 1, added = 1,
            removed = id.toLong(), path = "/fixture/$id.wav", format = "wav", size = 100,
            sampleRate = 8000, channelCount = 1, bitrate = 0, isBookmarked = false,
            isWaveformProcessed = false, isMovedToRecycle = true, amps = intArrayOf()).toRecord()
    }.toMutableList()

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        coEvery { data.getMovedToRecycleRecords(any(), any()) } answers {
            rows.drop((firstArg<Int>() - 1) * secondArg<Int>()).take(secondArg())
        }
        coEvery { operations.restore(any()) } answers { remove(firstArg()) }
        coEvery { operations.delete(any()) } answers { remove(firstArg()) }
    }
    @After fun cleanup() { store.clear(); Dispatchers.resetMain() }
    private fun remove(id: Long): RecordResult<Unit> { rows.removeAll { it.id == id }; return RecordResult.Success(Unit) }
    private fun viewModel() = DeletedRecordsViewModel(data, dispatcher, dispatcher,
        ApplicationProvider.getApplicationContext<Application>(), operations).also { store.put("trash", it) }

    @Test fun restoringARowRefillsThePageAndKeepsAllOlderRowsReachable() = runTest(dispatcher) {
        val vm = viewModel(); advanceUntilIdle()
        vm.restoreRecord(1); advanceUntilIdle()
        assertTrue(vm.state.value.hasMoreData)
        assertEquals(DEFAULT_PAGE_SIZE, vm.state.value.records.size)
        vm.loadNextPage(); advanceUntilIdle()
        vm.loadNextPage(); advanceUntilIdle()
        assertEquals(rows.map { it.id }, vm.state.value.records.map { it.recordId })
        assertFalse(vm.state.value.hasMoreData)
    }

    @Test fun deletingFromTheSecondPageReloadsThePrefixWithoutSkippingTheShiftedRow() = runTest(dispatcher) {
        val vm = viewModel(); advanceUntilIdle()
        vm.loadNextPage(); advanceUntilIdle()
        vm.deleteForeverRecord((DEFAULT_PAGE_SIZE + 2).toLong()); advanceUntilIdle()
        assertEquals(DEFAULT_PAGE_SIZE * 2, vm.state.value.records.size)
        assertTrue(vm.state.value.hasMoreData)
        vm.loadNextPage(); advanceUntilIdle()
        assertEquals(rows.map { it.id }, vm.state.value.records.map { it.recordId })
    }

    @Test fun aFailedPageCanBeRetriedWithoutAdvancingItsOffset() = runTest(dispatcher) {
        var failures = 1
        coEvery { data.getMovedToRecycleRecords(2, DEFAULT_PAGE_SIZE) } answers {
            if (failures-- > 0) throw IOException("Unavailable")
            rows.drop(DEFAULT_PAGE_SIZE).take(DEFAULT_PAGE_SIZE)
        }
        val vm = viewModel(); advanceUntilIdle()
        vm.loadNextPage(); advanceUntilIdle()
        assertFalse(vm.state.value.isShowLoadingProgress)
        vm.loadNextPage(); advanceUntilIdle()
        assertEquals(rows.take(DEFAULT_PAGE_SIZE * 2).map { it.id }, vm.state.value.records.map { it.recordId })
    }
}
