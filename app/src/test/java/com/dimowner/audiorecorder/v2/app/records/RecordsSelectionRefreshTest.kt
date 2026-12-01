package com.dimowner.audiorecorder.v2.app.records

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.RecordsDataSource
import com.dimowner.audiorecorder.v2.data.model.Record
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class RecordsSelectionRefreshTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val source = mockk<RecordsDataSource>(relaxed = true)
    private val saved = SavedStateHandle()
    private val prefs = mockk<PrefsV2>(relaxed = true)
    private lateinit var vm: RecordsViewModel
    private fun row(id: Long) = Record(id, "Recording $id", 1000, 0, 0, Long.MAX_VALUE,
        "/record-$id.wav", "wav", 100, 8000, 1, 0, false, false, false, intArrayOf(), "")
    private fun select(id: Long, name: String = "Recording $id") = vm.onAction(
        RecordsScreenAction.MultiSelectAddItem(RecordListItem(id, name, "", "0:01", 0, false)))
    private fun createVm() = RecordsViewModel(source, prefs, mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), dispatcher, dispatcher,
        ApplicationProvider.getApplicationContext<Application>(), savedStateHandle = saved)

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        every { prefs.recordedRecordId } returns -1
        every { prefs.activeRecordId } returns -1
        coEvery { source.getRecords(any<Int>(), any(), any(), any(), any()) } returns listOf(row(1), row(2))
        vm = createVm()
        vm.onStart(false); dispatcher.scheduler.runCurrent()
    }
    @After fun cleanup() { vm.viewModelScope.cancel(); Dispatchers.resetMain(); unmockkAll() }

    private fun resumeWithDelayedSelection(): CompletableDeferred<List<Record>> {
        vm.onStop()
        val result = CompletableDeferred<List<Record>>()
        coEvery { source.getRecords(listOf(1L)) } coAnswers { result.await() }
        vm.onStart(false); dispatcher.scheduler.runCurrent()
        coVerify(exactly = 1) { source.getRecords(listOf(1L)) }
        return result
    }

    @Test fun aLateRefreshDoesNotResurrectCancelledSelectionOrPersistIt() {
        select(1)
        val read = resumeWithDelayedSelection()
        vm.onAction(RecordsScreenAction.MultiSelectCancel)
        read.complete(listOf(row(1))); dispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.selection.ids.isEmpty())
        assertArrayEquals(longArrayOf(), saved.get<LongArray>("records.selection"))
    }

    @Test fun aLateRefreshPreservesRecordsAddedToSelection() {
        select(1)
        val read = resumeWithDelayedSelection()
        select(2)
        read.complete(listOf(row(1))); dispatcher.scheduler.runCurrent()
        assertEquals(listOf(1L, 2L), vm.state.value.selection.ids)
        assertArrayEquals(longArrayOf(1, 2), saved.get<LongArray>("records.selection"))
    }

    @Test fun cancellingAndReselectingTheSameIdStillInvalidatesTheOldRefresh() {
        select(1)
        val read = resumeWithDelayedSelection()
        vm.onAction(RecordsScreenAction.MultiSelectCancel)
        select(1, "New selection details")
        read.complete(listOf(row(1))); dispatcher.scheduler.runCurrent()
        assertEquals("New selection details", vm.state.value.selectedRecords.single().name)
        assertArrayEquals(longArrayOf(1), saved.get<LongArray>("records.selection"))
    }

    @Test fun anUnchangedSelectionStillReceivesFreshMetadataAndPrunesDeletedRows() {
        select(1)
        val read = resumeWithDelayedSelection()
        read.complete(listOf(row(1).copy(name = "Renamed"))); dispatcher.scheduler.runCurrent()
        assertEquals("Renamed", vm.state.value.selectedRecords.single().name)
        coEvery { source.getRecords(listOf(1L)) } returns emptyList()
        vm.onStop(); vm.onStart(false); dispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.selection.ids.isEmpty())
        assertArrayEquals(longArrayOf(), saved.get<LongArray>("records.selection"))
    }

    @Test fun persistedSelectionIsRestoredEvenOutsideTheLoadedPage() {
        vm.viewModelScope.cancel()
        saved["records.selection"] = longArrayOf(90)
        coEvery { source.getRecords(listOf(90L)) } returns listOf(row(90))
        vm = createVm()
        vm.onStart(false); dispatcher.scheduler.runCurrent()
        assertEquals(listOf(90L), vm.state.value.selection.ids)
        assertArrayEquals(longArrayOf(90), saved.get<LongArray>("records.selection"))
    }

    @Test fun thePlayerCardIsRestoredWithoutLoadingItsListPage() {
        every { prefs.activeRecordId } returns 90
        coEvery { source.getRecords(any<Int>(), any(), any(), any(), any()) } returns (1L..50L).map(::row)
        coEvery { source.getRecord(90) } returns row(90)
        vm.onStop(); vm.onStart(true); dispatcher.scheduler.runCurrent()
        assertEquals(50, vm.state.value.recordsMap.values.flatten().size)
        assertEquals(90L, vm.state.value.activeRecord?.recordId)
        assertTrue(vm.state.value.showRecordPlaybackPanel)
        coVerify(exactly = 0) { source.getRecords(2, any(), any(), any(), any()) }
    }

    @Test fun switchingPlaybackDuringTheLookupKeepsTheNewPlayerTarget() {
        var active = 90L
        every { prefs.activeRecordId } answers { active }
        every { prefs.activeRecordId = any() } answers { active = firstArg() }
        val read = CompletableDeferred<Record?>()
        coEvery { source.getRecord(90) } coAnswers { read.await() }
        vm.onStop(); vm.onStart(true); dispatcher.scheduler.runCurrent()
        vm.onAction(RecordsScreenAction.PlayRecord(RecordListItem(2, "New player", "", "0:01", 0, false)))
        read.complete(row(90)); dispatcher.scheduler.runCurrent()
        assertEquals(2L, vm.state.value.activeRecord?.recordId)
        assertEquals(2L, prefs.activeRecordId)
        assertTrue(vm.state.value.showRecordPlaybackPanel)
    }
}
