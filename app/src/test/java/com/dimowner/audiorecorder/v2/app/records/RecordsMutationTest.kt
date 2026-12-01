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

    private fun item(id: Long) = RecordListItem(id, "Recording $id", "", "0:01", 0, false)

    @Test fun aLateDescriptionSaveLeavesTheNewDialogAndTargetIntact() = runTest(dispatcher) {
        val saved = CompletableDeferred<Boolean>()
        coEvery { source.updateRecordDescription(1, "note one", false) } coAnswers { saved.await() }
        vm.onEditDescriptionRequest(item(1)); vm.saveRecordDescription(1, "note one", false)
        vm.onEditDescriptionDismiss(); vm.onEditDescriptionRequest(item(2))
        saved.complete(true); runCurrent()
        assertTrue(vm.state.value.showEditDescriptionDialog)
        assertEquals(2L, vm.state.value.operationSelectedRecord!!.recordId)
        assertFalse(vm.state.value.isSavingDescription)
    }

    @Test fun reopeningTheSameNoteCreatesANewDialogOwner() = runTest(dispatcher) {
        val saved = CompletableDeferred<Boolean>()
        coEvery { source.updateRecordDescription(1, "old submission", false) } coAnswers { saved.await() }
        vm.onEditDescriptionRequest(item(1)); vm.saveRecordDescription(1, "old submission", false)
        vm.onEditDescriptionDismiss(); vm.onEditDescriptionRequest(item(1))
        assertTrue(vm.state.value.isSavingDescription)
        saved.complete(true); runCurrent()
        assertTrue(vm.state.value.showEditDescriptionDialog)
        assertFalse(vm.state.value.isSavingDescription)
    }

    @Test fun repeatedNoteSubmissionStartsOnlyOneWriteAndFailureKeepsTheDialogOpen() = runTest(dispatcher) {
        val saved = CompletableDeferred<Boolean>()
        coEvery { source.updateRecordDescription(1, any(), false) } coAnswers { saved.await() }
        vm.onEditDescriptionRequest(item(1)); vm.saveRecordDescription(1, "first", false)
        vm.saveRecordDescription(1, "second", false)
        coVerify(exactly = 1) { source.updateRecordDescription(1, any(), false) }
        assertTrue(vm.state.value.isSavingDescription)
        saved.complete(false); runCurrent()
        assertTrue(vm.state.value.showEditDescriptionDialog)
        assertFalse(vm.state.value.isSavingDescription)
    }

    @Test fun cancellationReleasesTheNoteSaveGuard() = runTest(dispatcher) {
        coEvery { source.updateRecordDescription(1, "cancelled", false) } throws CancellationException("Synthetic cancel")
        vm.onEditDescriptionRequest(item(1)); vm.saveRecordDescription(1, "cancelled", false); runCurrent()
        assertFalse(vm.state.value.isSavingDescription)
        coEvery { source.updateRecordDescription(1, "retry", false) } returns true
        vm.saveRecordDescription(1, "retry", false); runCurrent()
        assertFalse(vm.state.value.showEditDescriptionDialog)
    }

    @Test fun twoDifferentNotesCanSaveWithoutReleasingEachOthersBusyState() = runTest(dispatcher) {
        val one = CompletableDeferred<Boolean>(); val two = CompletableDeferred<Boolean>()
        coEvery { source.updateRecordDescription(1, any(), false) } coAnswers { one.await() }
        coEvery { source.updateRecordDescription(2, any(), false) } coAnswers { two.await() }
        vm.onEditDescriptionRequest(item(1)); vm.saveRecordDescription(1, "one", false)
        vm.onEditDescriptionDismiss(); vm.onEditDescriptionRequest(item(2)); vm.saveRecordDescription(2, "two", false)
        one.complete(true); runCurrent()
        assertTrue(vm.state.value.isSavingDescription)
        assertEquals(2L, vm.state.value.operationSelectedRecord!!.recordId)
        two.complete(true); runCurrent()
        assertFalse(vm.state.value.showEditDescriptionDialog)
        assertFalse(vm.state.value.isSavingDescription)
    }

    @Test fun aLateRenameCannotCloseANewerNoteDialog() = runTest(dispatcher) {
        val renamed = CompletableDeferred<Boolean>()
        coEvery { source.renameRecord(match { it.id == 1L }, "renamed") } coAnswers { renamed.await() }
        vm.onRenameRecordRequest(item(1)); vm.renameRecord(1, "renamed")
        vm.onRenameRecordDismiss(); vm.onEditDescriptionRequest(item(2))
        renamed.complete(true); runCurrent()
        assertTrue(vm.state.value.showEditDescriptionDialog)
        assertEquals(2L, vm.state.value.operationSelectedRecord!!.recordId)
    }

    @Test fun aLateRecycleCannotClearANewerNoteTarget() = runTest(dispatcher) {
        val recycled = CompletableDeferred<Boolean>()
        coEvery { source.moveRecordToRecycle(1) } coAnswers { recycled.await() }
        vm.onMoveToRecycleRecordRequest(item(1)); vm.onAction(RecordsScreenAction.MoveRecordToRecycle(1))
        vm.onMoveToRecycleRecordDismiss(); vm.onEditDescriptionRequest(item(2))
        recycled.complete(true); runCurrent()
        assertTrue(vm.state.value.showEditDescriptionDialog)
        assertEquals(2L, vm.state.value.operationSelectedRecord!!.recordId)
    }

    @Test fun aLateFlagWritePreservesTheNewPlayerCard() = runTest(dispatcher) {
        val flagged = CompletableDeferred<Boolean>()
        coEvery { source.setFlag(1, true) } coAnswers { flagged.await() }
        vm.onAction(RecordsScreenAction.PlayRecord(item(1)))
        vm.onAction(RecordsScreenAction.BookmarkActiveRecord)
        vm.onAction(RecordsScreenAction.PlayRecord(item(2)))
        flagged.complete(true); runCurrent()
        assertEquals(2L, active)
        assertEquals(2L, vm.state.value.activeRecord!!.recordId)
        assertFalse(vm.state.value.activeRecord!!.isBookmarked)
    }

    @Test fun aLateFlagWriteChangesOnlyTheFlagOfTheCurrentCard() = runTest(dispatcher) {
        val flagged = CompletableDeferred<Boolean>()
        coEvery { source.setFlag(1, true) } coAnswers { flagged.await() }
        vm.onAction(RecordsScreenAction.PlayRecord(item(1)))
        vm.onAction(RecordsScreenAction.BookmarkActiveRecord)
        vm.onAction(RecordsScreenAction.PlayRecord(item(1).copy(name = "fresh name", description = "fresh note")))
        flagged.complete(true); runCurrent()
        assertEquals("fresh name", vm.state.value.activeRecord!!.name)
        assertEquals("fresh note", vm.state.value.activeRecord!!.description)
        assertTrue(vm.state.value.activeRecord!!.isBookmarked)
    }


    @Test fun aRejectedFlagWriteDoesNotPublishAnUnpersistedFlag() = runTest(dispatcher) {
        coEvery { source.setFlag(1, true) } returns false
        vm.onAction(RecordsScreenAction.PlayRecord(item(1)))
        vm.onAction(RecordsScreenAction.BookmarkActiveRecord); runCurrent()
        assertFalse(vm.state.value.activeRecord!!.isBookmarked)
    }

    @Test fun aFlagIoFailureKeepsTheCardAndAllowsARetry() = runTest(dispatcher) {
        vm.onAction(RecordsScreenAction.PlayRecord(item(1)))
        coEvery { source.setFlag(1, true) } throws java.io.IOException("Synthetic write failure")
        vm.onAction(RecordsScreenAction.BookmarkActiveRecord); runCurrent()
        assertFalse(vm.state.value.activeRecord!!.isBookmarked)
        coEvery { source.setFlag(1, true) } returns true
        vm.onAction(RecordsScreenAction.BookmarkActiveRecord); runCurrent()
        assertTrue(vm.state.value.activeRecord!!.isBookmarked)
    }

}
