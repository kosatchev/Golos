package com.dimowner.audiorecorder.v2.app.records

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.v2.data.*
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
class RecordsMutationTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val source = mockk<RecordsDataSource>(relaxed = true)
    private val player = mockk<PlayerContractNew.Player>(relaxed = true)
    private val prefs = mockk<PrefsV2>(relaxed = true)
    private var active = -1L
    private lateinit var vm: RecordsViewModel
    private fun record(id: Long) = Record(id, "Recording $id", 1000, 0, 0, Long.MAX_VALUE,
        "/record-$id.wav", "wav", 100, 8000, 1, 0, false, false, false, intArrayOf(), "")
    private fun select(vararg ids: Long) = ids.forEach {
        vm.onAction(RecordsScreenAction.MultiSelectAddItem(RecordListItem(it, "Recording $it", "", "0:01", 0, false)))
    }
    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        every { prefs.recordedRecordId } returns -1
        every { prefs.activeRecordId } answers { active }
        every { prefs.activeRecordId = any() } answers { active = firstArg() }
        coEvery { source.getRecord(any()) } answers { record(firstArg()) }
        vm = RecordsViewModel(source, prefs, player, mockk(relaxed = true), mockk(relaxed = true),
            dispatcher, dispatcher, ApplicationProvider.getApplicationContext<Application>(), savedStateHandle = SavedStateHandle())
    }
    @After fun cleanup() { vm.viewModelScope.cancel(); Dispatchers.resetMain(); unmockkAll() }

    @Test fun successfulRestoreClearsLoadingAndReloadsTheCurrentSearch() {
        vm.onAction(RecordsScreenAction.UpdateSearchQuery("Interview"))
        clearMocks(source, answers = false)
        coEvery { source.restoreRecordFromRecycle(1) } returns true
        active = 2
        vm.handleRestoreRecordFromRecycle(1)
        dispatcher.scheduler.runCurrent()
        assertFalse(vm.state.value.isShowLoadingProgress)
        assertEquals(2L, active)
        coVerify { source.getRecords(1, DEFAULT_PAGE_SIZE, any(), any(), "Interview") }
    }

    @Test fun failedRestoreAndFailedMetadataReadBothClearLoading() {
        coEvery { source.restoreRecordFromRecycle(1) } returns false
        vm.handleRestoreRecordFromRecycle(1)
        assertFalse(vm.state.value.isShowLoadingProgress)
        coEvery { source.restoreRecordFromRecycle(1) } returns true
        coEvery { source.getRecord(1) } throws java.io.IOException("Unavailable")
        vm.handleRestoreRecordFromRecycle(1)
        assertFalse(vm.state.value.isShowLoadingProgress)
    }

    @Test fun recyclingTheActiveRecordStopsPausedOrPreparingPlaybackAfterConfirmation() {
        active = 1
        every { player.isPlaying() } returns false
        coEvery { source.moveRecordToRecycle(1) } returns true
        select(1)
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycle)
        verify(exactly = 1) { player.stop() }
        assertEquals(-1L, active)
        assertFalse(vm.state.value.showRecordPlaybackPanel)
    }

    @Test fun failedBatchDoesNotStopPlaybackOrClearTheActiveRecord() {
        active = 1
        coEvery { source.moveRecordToRecycle(1) } returns false
        select(1)
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycle)
        verify(exactly = 0) { player.stop() }
        assertEquals(1L, active)
        assertFalse(vm.state.value.isShowLoadingProgress)
    }

    @Test fun partialSuccessOnlyStopsARecordThatWasActuallyRecycled() {
        active = 2
        coEvery { source.moveRecordToRecycle(1) } returns true
        coEvery { source.moveRecordToRecycle(2) } returns false
        select(1, 2)
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycle)
        verify(exactly = 0) { player.stop() }
        assertEquals(2L, active)
    }

    @Test fun switchingTracksDuringDeletionKeepsTheNewPlayerTarget() {
        active = 1
        val confirmation = CompletableDeferred<Boolean>()
        coEvery { source.moveRecordToRecycle(1) } coAnswers { confirmation.await() }
        select(1)
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycle)
        active = 2
        confirmation.complete(true)
        dispatcher.scheduler.runCurrent()
        verify(exactly = 0) { player.stop() }
        assertEquals(2L, active)
    }

    @Test fun aCancelledBatchStillStopsItsConfirmedRecycledRecord() {
        active = 1
        coEvery { source.moveRecordToRecycle(1) } returns true
        coEvery { source.moveRecordToRecycle(2) } throws CancellationException("Cancelled")
        select(1, 2)
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycle)
        verify(exactly = 1) { player.stop() }
        assertEquals(-1L, active)
        assertEquals(listOf(2L), vm.state.value.selectedRecords.map { it.recordId })
        assertFalse(vm.state.value.isShowLoadingProgress)
    }

    @Test fun cancellationOnReturningFromIoStillReconcilesACommittedBatch() {
        active = 1
        coEvery { source.moveRecordToRecycle(1) } coAnswers { vm.viewModelScope.cancel(); true }
        select(1)
        vm.onAction(RecordsScreenAction.MultiSelectMoveToRecycle)
        verify(exactly = 1) { player.stop() }
        assertEquals(-1L, active)
    }

    @Test fun cancellationOnReturningFromIoStillReconcilesASingleDeletion() {
        active = 1
        coEvery { source.moveRecordToRecycle(1) } coAnswers { vm.viewModelScope.cancel(); true }
        vm.onAction(RecordsScreenAction.MoveRecordToRecycle(1))
        verify(exactly = 1) { player.stop() }
        assertEquals(-1L, active)
    }

    @Test fun aSingleDeletionWaitsForSuccessBeforeStoppingPlayback() {
        active = 1
        val confirmation = CompletableDeferred<Boolean>()
        coEvery { source.moveRecordToRecycle(1) } coAnswers { confirmation.await() }
        vm.onAction(RecordsScreenAction.MoveRecordToRecycle(1))
        verify(exactly = 0) { player.stop() }
        confirmation.complete(true)
        dispatcher.scheduler.runCurrent()
        verify(exactly = 1) { player.stop() }
        assertEquals(-1L, active)
        assertFalse(vm.state.value.isShowLoadingProgress)
    }
}
