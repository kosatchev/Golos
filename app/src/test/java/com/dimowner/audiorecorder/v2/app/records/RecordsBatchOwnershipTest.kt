package com.dimowner.audiorecorder.v2.app.records

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.audio.AudioExportService
import com.dimowner.audiorecorder.v2.data.*
import com.dimowner.audiorecorder.v2.data.model.Record
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class RecordsBatchOwnershipTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val source = mockk<RecordsDataSource>(relaxed = true)
    private val saved = SavedStateHandle()
    private lateinit var vm: RecordsViewModel
    private val rows = (1L..3L).associateWith { id -> Record(id, "Recording $id", 1000, 1, 1, Long.MAX_VALUE,
        "content://review/audio/$id.wav", "wav", 100, 8000, 1, 0, false, false, false, intArrayOf(), "") }.toMutableMap()
    private fun item(id: Long) = RecordListItem(id, "Recording $id", "", "0:01", 0, false)
    private fun select(vararg ids: Long) = ids.forEach { vm.onAction(RecordsScreenAction.MultiSelectAddItem(item(it))) }
    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        val prefs = mockk<PrefsV2>(relaxed = true)
        every { prefs.recordedRecordId } returns -1
        every { prefs.activeRecordId } returns -1
        coEvery { source.getRecords(any<Int>(), any(), any(), any(), any()) } answers { rows.values.toList() }
        coEvery { source.getRecords(any<List<Long>>()) } answers { firstArg<List<Long>>().mapNotNull(rows::get) }
        vm = RecordsViewModel(source, prefs, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            dispatcher, dispatcher, ApplicationProvider.getApplicationContext<Application>(), savedStateHandle = saved)
        vm.sharing = mockk(relaxed = true)
        vm.onStart(false); dispatcher.scheduler.runCurrent()
    }
    @After fun cleanup() { vm.viewModelScope.cancel(); Dispatchers.resetMain(); unmockkAll() }
    private fun delayedRecycle(): CompletableDeferred<Boolean> {
        val finish = CompletableDeferred<Boolean>()
        coEvery { source.moveRecordToRecycle(1) } coAnswers { finish.await().also { if (it) rows.remove(1) } }
        select(1)
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycleRequest)
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycle)
        return finish
    }
    private fun newDeleteConfirmation() {
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycleDismiss)
        vm.onAction(RecordsScreenAction.MultiSelectCancel)
        select(2)
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycleRequest)
    }

    @Test fun anOlderRecycleKeepsTheNewSelectionAndItsConfirmation() {
        val finish = delayedRecycle()
        newDeleteConfirmation()
        finish.complete(true); dispatcher.scheduler.runCurrent()
        assertEquals(listOf(2L), vm.state.value.selection.ids)
        assertArrayEquals(longArrayOf(2), saved.get<LongArray>("records.selection"))
        assertTrue(vm.state.value.showMoveToRecycleMultipleDialog)
        coVerify(exactly = 0) { source.moveRecordToRecycle(2) }
    }

    @Test fun aRecycleCompletionCannotCloseANewerExportConfirmation() {
        val finish = delayedRecycle()
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycleDismiss)
        vm.onAction(RecordsScreenAction.MultiSelectCancel); select(2)
        vm.onAction(RecordsScreenAction.MultiSelectSaveAsRequest)
        finish.complete(true); dispatcher.scheduler.runCurrent()
        assertEquals(listOf(2L), vm.state.value.selection.ids)
        assertTrue(vm.state.value.showSaveAsMultipleDialog)
    }

    @Test fun aNormalRecycleStillClearsItsOwnSelectionAndConfirmationAfterARefresh() {
        val finish = delayedRecycle()
        vm.onAction(RecordsScreenAction.RefreshLibraryList); dispatcher.scheduler.runCurrent()
        finish.complete(true); dispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.selection.ids.isEmpty())
        assertFalse(vm.state.value.showMoveToRecycleMultipleDialog)
        assertArrayEquals(longArrayOf(), saved.get<LongArray>("records.selection"))
    }

    @Test fun partialSuccessRetainsOnlyTheFailedIdsForRetry() {
        coEvery { source.moveRecordToRecycle(1) } answers { rows.remove(1); true }
        coEvery { source.moveRecordToRecycle(2) } returns false
        select(1, 2)
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycleRequest)
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycle)
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(2L), vm.state.value.selection.ids)
        assertFalse(vm.state.value.showMoveToRecycleMultipleDialog)
    }

    @Test fun anOlderShareKeepsANewSelection() {
        val finish = CompletableDeferred<RecordResult<Unit>>()
        coEvery { vm.sharing.share(listOf(1L)) } coAnswers { finish.await() }
        select(1)
        vm.onAction(RecordsScreenAction.MultiSelectShare(listOf(item(1))))
        vm.onAction(RecordsScreenAction.MultiSelectCancel); select(2)
        finish.complete(RecordResult.Success(Unit)); dispatcher.scheduler.runCurrent()
        assertEquals(listOf(2L), vm.state.value.selection.ids)
    }

    @Test fun aMetadataRefreshDoesNotTakeOwnershipAwayFromTheCurrentShare() {
        val finish = CompletableDeferred<RecordResult<Unit>>()
        coEvery { vm.sharing.share(listOf(2L, 1L)) } coAnswers { finish.await() }
        coEvery { source.getRecords(listOf(2L, 1L)) } returns listOf(rows.getValue(1), rows.getValue(2))
        select(2, 1)
        vm.onAction(RecordsScreenAction.MultiSelectShare(listOf(item(2), item(1))))
        vm.onAction(RecordsScreenAction.RefreshLibraryList); dispatcher.scheduler.runCurrent()
        finish.complete(RecordResult.Success(Unit)); dispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.selection.ids.isEmpty())
    }

    @Test fun aDelayedExportUsesSubmittedIdsAndKeepsTheNewConfirmation() {
        val finish = CompletableDeferred<List<Record>>()
        coEvery { source.getRecords(listOf(1L)) } coAnswers { finish.await() }
        select(1)
        vm.onAction(RecordsScreenAction.MultiSelectSaveAsRequest)
        vm.onAction(RecordsScreenAction.MultiSelectSaveAs)
        vm.onAction(RecordsScreenAction.MultiSelectSaveAsDismiss)
        vm.onAction(RecordsScreenAction.MultiSelectCancel); select(2)
        vm.onAction(RecordsScreenAction.MultiSelectSaveAsRequest)
        finish.complete(listOf(rows.getValue(1))); dispatcher.scheduler.runCurrent()
        val intent = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedService
        assertArrayEquals(longArrayOf(1), requireNotNull(intent).getLongArrayExtra(AudioExportService.IDS))
        assertEquals(listOf(2L), vm.state.value.selection.ids)
        assertTrue(vm.state.value.showSaveAsMultipleDialog)
    }

    @Test fun anOlderFolderMoveKeepsTheNewSelectionAndItsConfirmation() {
        select(1)
        val completed = RecordsScreenAction.RecordsMoved(vm.state.value.selectionGeneration)
        vm.onAction(RecordsScreenAction.MultiSelectCancel); select(2)
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycleRequest)
        vm.onAction(completed)
        assertEquals(listOf(2L), vm.state.value.selection.ids)
        assertArrayEquals(longArrayOf(2), saved.get<LongArray>("records.selection"))
        assertTrue(vm.state.value.showMoveToRecycleMultipleDialog)
    }

    @Test fun cancellingAndReselectingTheSameIdInvalidatesTheOldFolderMove() {
        select(1)
        val completed = RecordsScreenAction.RecordsMoved(vm.state.value.selectionGeneration)
        vm.onAction(RecordsScreenAction.MultiSelectCancel); select(1)
        vm.onAction(completed)
        assertEquals(listOf(1L), vm.state.value.selection.ids)
    }

    @Test fun anUnchangedFolderMoveClearsItsOwnSelectionAndSavedIds() {
        select(1)
        val completed = RecordsScreenAction.RecordsMoved(vm.state.value.selectionGeneration)
        vm.onAction(completed)
        assertTrue(vm.state.value.selection.ids.isEmpty())
        assertArrayEquals(longArrayOf(), saved.get<LongArray>("records.selection"))
    }

    @Test fun aMetadataRefreshPreservesFolderMoveOwnership() {
        select(2, 1)
        val completed = RecordsScreenAction.RecordsMoved(vm.state.value.selectionGeneration)
        rows[1] = rows.getValue(1).copy(name = "Updated metadata")
        vm.onAction(RecordsScreenAction.RefreshLibraryList); dispatcher.scheduler.runCurrent()
        assertEquals(completed.selectionGeneration, vm.state.value.selectionGeneration)
        vm.onAction(completed)
        assertTrue(vm.state.value.selection.ids.isEmpty())
    }

    @Test fun aSingleRecordMoveCannotClearALaterMultiSelection() {
        val completed = RecordsScreenAction.RecordsMoved(vm.state.value.selectionGeneration)
        select(2)
        vm.onAction(completed)
        assertEquals(listOf(2L), vm.state.value.selection.ids)
    }
}
