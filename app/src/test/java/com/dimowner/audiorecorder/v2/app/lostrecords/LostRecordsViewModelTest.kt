package com.dimowner.audiorecorder.v2.app.lostrecords

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.RecordsDataSource
import com.dimowner.audiorecorder.v2.data.model.Record
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LostRecordsViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val data = mockk<RecordsDataSource>()
    private lateinit var vm: LostRecordsViewModel
    private fun row(id: Long) = Record(id, "missing$id", 1000, 1, 1, Long.MAX_VALUE,
        "/missing$id.wav", "wav", 100, 8000, 1, 0, false, false, false, intArrayOf(), "")

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        coEvery { data.getRecords(listOf(1L, 2L)) } returns listOf(row(1), row(2))
        vm = LostRecordsViewModel(data, dispatcher, dispatcher, ApplicationProvider.getApplicationContext<Application>())
        vm.loadRecordsByIds("1,2")
    }
    @After fun cleanup() { vm.viewModelScope.cancel(); Dispatchers.resetMain(); unmockkAll() }

    @Test fun aBatchKeepsRowsWhoseDeletionWasRejected() = runTest(dispatcher) {
        coEvery { data.deleteLostRecord(1) } returns true
        coEvery { data.deleteLostRecord(2) } returns false
        vm.deleteAllRecords(); runCurrent()
        assertEquals(listOf(2L), vm.state.value.records.map { it.recordId })
    }

    @Test fun rejectedSingleDeletionKeepsItsRow() = runTest(dispatcher) {
        coEvery { data.deleteLostRecord(1) } returns false
        vm.deleteRecord(1); runCurrent()
        assertEquals(listOf(1L, 2L), vm.state.value.records.map { it.recordId })
    }
}
