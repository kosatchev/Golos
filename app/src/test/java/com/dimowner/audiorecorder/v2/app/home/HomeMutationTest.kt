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
        vm.deleteActiveRecord()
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
        vm.deleteActiveRecord(); runCurrent()
        verify(exactly = 1) { engine.stop() }
        assertEquals(-1L, active)
    }

    @Test fun failedRecyclePreservesPlaybackAndTheActiveRecord() = runTest(dispatcher) {
        every { engine.isPlaying() } returns true
        callback.captured.onStartPlay()
        coEvery { records.moveRecordToRecycle(1) } returns false
        vm.deleteActiveRecord(); runCurrent()
        verify(exactly = 0) { engine.stop() }
        assertEquals(1L, active)
        assertTrue(vm.state.value.showPause)
        assertFalse(vm.state.value.isShowLoadingProgress)
    }

    @Test fun switchingRecordsWhileDeletionWaitsPreservesTheNewPlayerAndPosition() = runTest(dispatcher) {
        val confirmation = CompletableDeferred<Boolean>()
        coEvery { records.moveRecordToRecycle(1) } coAnswers { confirmation.await() }
        vm.deleteActiveRecord()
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
        vm.deleteActiveRecord(); runCurrent()
        verify(exactly = 1) { engine.stop() }
        assertEquals(-1L, active)
        assertFalse(vm.state.value.isShowLoadingProgress)
    }

    @Test fun cancellationWithoutConfirmationPreservesThePlayer() = runTest(dispatcher) {
        coEvery { records.moveRecordToRecycle(1) } throws CancellationException("Cancelled")
        vm.deleteActiveRecord(); runCurrent()
        verify(exactly = 0) { engine.stop() }
        assertEquals(1L, active)
        assertFalse(vm.state.value.isShowLoadingProgress)
    }
}
