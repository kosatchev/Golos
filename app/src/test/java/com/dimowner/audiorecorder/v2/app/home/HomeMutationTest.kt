package com.dimowner.audiorecorder.v2.app.home

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.util.AudioManagerHelper
import com.dimowner.audiorecorder.util.BluetoothMicState
import com.dimowner.audiorecorder.v2.audio.PlaybackController
import com.dimowner.audiorecorder.v2.data.*
import com.dimowner.audiorecorder.v2.data.model.*
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class HomeMutationTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val records = mockk<RecordsDataSource>(relaxed = true)
    private val prefs = mockk<PrefsV2>(relaxed = true)
    private val engine = mockk<PlayerContractNew.Player>(relaxed = true)
    private val callback = slot<PlayerContractNew.PlayerCallback>()
    private lateinit var vm: HomeViewModel
    private lateinit var player: PlaybackController
    private var active = 1L
    private fun row(id: Long) = Record(id, "test$id", 6000, 0, 0, Long.MAX_VALUE, "/home-mutation-$id.wav", "wav",
        10000, 8000, 1, 128000, false, true, false, intArrayOf(10, 100), "")

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        every { prefs.recordedRecordId } returns -1
        every { prefs.activeRecordId } answers { active }
        every { prefs.activeRecordId = any() } answers { active = firstArg() }
        every { prefs.settingAudioSource } returns AudioSource.MIC
        val audio = mockk<AudioManagerHelper>(relaxed = true)
        every { audio.bluetoothMicState } returns MutableStateFlow(BluetoothMicState())
        every { engine.addPlayerCallback(capture(callback)) } just Runs
        every { engine.stop() } answers { callback.captured.onStopPlay() }
        coEvery { records.getActiveRecord() } answers { active.takeIf { it > 0 }?.let(::row) }
        coEvery { records.getRecord(any()) } answers { row(firstArg()) }
        player = PlaybackController(engine)
        vm = HomeViewModel(records, mockk(relaxed = true), prefs, player, audio,
            mockk(relaxed = true), dispatcher, dispatcher, ApplicationProvider.getApplicationContext<Application>())
        vm.onStart(); dispatcher.scheduler.runCurrent()
        player.play(row(active).path)
        clearMocks(engine, answers = false, recordedCalls = true)
    }
    @After fun cleanup() { vm.viewModelScope.cancel(); Dispatchers.resetMain(); unmockkAll() }

    @Test fun deletingAPausedRecordStopsItsPlayerAfterConfirmation() = runTest(dispatcher) {
        every { engine.isPlaying() } returns false
        every { engine.isPaused() } returns true
        callback.captured.onPausePlay()
        val confirmation = CompletableDeferred<Boolean>()
        coEvery { records.moveRecordToRecycle(1) } coAnswers { confirmation.await() }
        vm.deleteRecord(1)
        verify(exactly = 0) { engine.stop() }
        confirmation.complete(true); runCurrent()
        verify(exactly = 1) { engine.stop() }
        assertEquals(-1L, active)
        assertFalse(vm.state.value.showStop)
        assertFalse(vm.state.value.isShowLoadingProgress)
    }

    @Test fun deletionAlsoStopsAPlayerThatIsStillPreparing() = runTest(dispatcher) {
        every { engine.isPlaying() } returns false
        every { engine.isPaused() } returns false
        coEvery { records.moveRecordToRecycle(1) } returns true
        vm.deleteRecord(1); runCurrent()
        verify(exactly = 1) { engine.stop() }
        assertEquals(-1L, active)
    }

    @Test fun failedRecyclePreservesPlaybackAndTheActiveRecord() = runTest(dispatcher) {
        every { engine.isPlaying() } returns true
        callback.captured.onStartPlay()
        coEvery { records.moveRecordToRecycle(1) } returns false
        vm.deleteRecord(1); runCurrent()
        verify(exactly = 0) { engine.stop() }
        assertEquals(1L, active)
        assertTrue(vm.state.value.showPause)
        assertFalse(vm.state.value.isShowLoadingProgress)
    }

    @Test fun switchingRecordsWhileDeletionWaitsPreservesTheNewPlayerAndPosition() = runTest(dispatcher) {
        val confirmation = CompletableDeferred<Boolean>()
        coEvery { records.moveRecordToRecycle(1) } coAnswers { confirmation.await() }
        vm.deleteRecord(1)
        active = 2
        player.play(row(2).path)
        vm.onStart(); runCurrent()
        callback.captured.onStartPlay(); callback.captured.onPlayProgress(2400)
        confirmation.complete(true); runCurrent()
        verify(exactly = 0) { engine.stop() }
        assertEquals(2L, active)
        assertEquals(2L, vm.state.value.recordId)
        assertEquals(2400L, vm.state.value.waveformState.progressMills)
    }

    @Test fun cancellationReturningFromIoStillStopsTheConfirmedDeletedRecord() = runTest(dispatcher) {
        coEvery { records.moveRecordToRecycle(1) } coAnswers { vm.viewModelScope.cancel(); true }
        vm.deleteRecord(1); runCurrent()
        verify(exactly = 1) { engine.stop() }
        assertEquals(-1L, active)
        assertFalse(vm.state.value.isShowLoadingProgress)
    }

    @Test fun cancellationWithoutConfirmationPreservesThePlayer() = runTest(dispatcher) {
        coEvery { records.moveRecordToRecycle(1) } throws CancellationException("Cancelled")
        vm.deleteRecord(1); runCurrent()
        verify(exactly = 0) { engine.stop() }
        assertEquals(1L, active)
        assertFalse(vm.state.value.isShowLoadingProgress)
    }

    @Test fun aConfirmationKeepsItsCapturedTargetAfterAnImportSelectsAnotherRecord() = runTest(dispatcher) {
        val target = HomeRecordDialog(vm.state.value.recordId, vm.state.value.recordName, HomeRecordOperation.DELETE)
        active = 2; player.play(row(2).path)
        vm.onStart(); runCurrent()
        coEvery { records.moveRecordToRecycle(1) } returns true
        clearMocks(engine, answers = false, recordedCalls = true)
        vm.onAction(HomeScreenAction.DeleteRecord(target.recordId)); runCurrent()
        coVerify(exactly = 1) { records.moveRecordToRecycle(1) }
        coVerify(exactly = 0) { records.moveRecordToRecycle(2) }
        assertEquals(2L, active)
        assertEquals(2L, vm.state.value.recordId)
        verify(exactly = 0) { engine.stop() }
    }

    @Test fun renameUsesTheConfirmedIdAfterTheVisibleSelectionChanges() = runTest(dispatcher) {
        val target = HomeRecordDialog(1, "test1", HomeRecordOperation.RENAME)
        active = 2; vm.onStart(); runCurrent()
        coEvery { records.renameRecord(match { it.id == 1L }, "new name") } returns true
        vm.onAction(HomeScreenAction.RenameRecord(target.recordId, "new name")); runCurrent()
        coVerify(exactly = 1) { records.renameRecord(match { it.id == 1L }, "new name") }
        coVerify(exactly = 0) { records.renameRecord(match { it.id == 2L }, any()) }
        assertEquals(2L, vm.state.value.recordId)
        assertEquals("test2", vm.state.value.recordName)
        assertFalse(vm.state.value.isShowLoadingProgress)
        verify(exactly = 0) { engine.relocateSource(any(), any()) }
    }

    @Test fun renamingTheSelectedAudioKeepsItsPositionMarkersRepeatAndZoom() = runTest(dispatcher) {
        val before = row(1)
        val after = before.copy(name = "renamed", path = "/renamed.wav")
        var renamed = false
        var bounds: com.dimowner.audiorecorder.v2.audio.PlaybackInterval? = null
        every { engine.setPlaybackInterval(any()) } answers { bounds = firstArg() }
        every { engine.getPlaybackInterval() } answers { bounds }
        coEvery { records.getActiveRecord() } answers { if (renamed) after else before }
        coEvery { records.renameRecord(match { it.id == 1L }, "renamed") } answers { renamed = true; true }
        vm.selectPlaybackRange(before.path, 1000, 4000)
        vm.togglePlaybackRepeat()
        vm.setPlaybackViewport(2200, 2f)
        vm.renameRecord(1, "renamed"); runCurrent()
        val state = vm.state.value
        assertEquals(after.path, state.recordPath)
        assertEquals(2200L, state.waveformState.progressMills)
        assertEquals(2f, state.playbackZoom)
        assertEquals(1000L, state.playbackInterval?.a)
        assertEquals(4000L, state.playbackInterval?.b)
        assertTrue(state.playbackInterval?.repeat == true)
        assertEquals(state.playbackInterval, player.snapshot.value.interval)
        verify(exactly = 1) { engine.relocateSource(before.path, after.path) }
        verify(exactly = 0) { engine.stop() }
    }

    @Test fun aMissingRenameTargetDoesNotLeaveLoadingStuck() = runTest(dispatcher) {
        coEvery { records.getRecord(1) } returns null
        vm.renameRecord(1, "new name"); runCurrent()
        assertFalse(vm.state.value.isShowLoadingProgress)
        coVerify(exactly = 0) { records.renameRecord(any(), any()) }
    }

    @Test @Suppress("DEPRECATION") fun theDialogTargetSurvivesAndroidParcelRestoration() {
        val target = HomeRecordDialog(1, "old visible name", HomeRecordOperation.RENAME)
        val parcel = android.os.Parcel.obtain()
        try {
            parcel.writeParcelable(target, 0); parcel.setDataPosition(0)
            assertEquals(target, parcel.readParcelable<HomeRecordDialog>(HomeRecordDialog::class.java.classLoader))
        } finally { parcel.recycle() }
    }

    @Test fun exportUsesTheDialogIdEvenAfterSelectionChanges() = runTest(dispatcher) {
        mockkObject(com.dimowner.audiorecorder.v2.app.ExportPermissionActivity.Companion)
        every { com.dimowner.audiorecorder.v2.app.ExportPermissionActivity.requiresPermission(any()) } returns false
        mockkStatic(androidx.core.content.ContextCompat::class)
        val started = slot<android.content.Intent>()
        every { androidx.core.content.ContextCompat.startForegroundService(any(), capture(started)) } just Runs
        active = 2; vm.onStart(); runCurrent()
        vm.onAction(HomeScreenAction.SaveRecordAs(1)); runCurrent()
        assertArrayEquals(longArrayOf(1), started.captured.getLongArrayExtra(com.dimowner.audiorecorder.v2.audio.AudioExportService.IDS))
    }

}
