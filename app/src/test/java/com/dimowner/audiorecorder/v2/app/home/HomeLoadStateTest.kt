package com.dimowner.audiorecorder.v2.app.home

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.util.AudioManagerHelper
import com.dimowner.audiorecorder.util.BluetoothMicState
import com.dimowner.audiorecorder.v2.audio.*
import com.dimowner.audiorecorder.v2.data.*
import com.dimowner.audiorecorder.v2.data.model.*
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class HomeLoadStateTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val records = mockk<RecordsDataSource>(relaxed = true)
    private val connections = mutableListOf<ServiceConnection>()
    private val store = ViewModelStore()
    private val pendingDecodes = mutableSetOf<Long>()
    private val decodeStarts = mutableListOf<Intent>()
    private val ownership = RecordingOwnership()
    private val audio = mockk<AudioManagerHelper>(relaxed = true)
    private var listener: WaveformDecodeServiceListener? = null
    private var selected = 1L
    private var recorded = -1L
    private var renameAfter = false
    private var current: Record? = row(1)
    private lateinit var vm: HomeViewModel
    private fun row(id: Long) = Record(id, "record$id", 6000, 1, 1, Long.MAX_VALUE,
        "/synthetic/home-$id.wav", "wav", 96044, 8000, 1, 0, false, true, false, intArrayOf(10), "note$id")
    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        val app = spyk(ApplicationProvider.getApplicationContext<Application>())
        every { app.applicationContext } returns app
        every { app.bindService(any(), capture(connections), any<Int>()) } returns true
        every { app.unbindService(any()) } just Runs
        every { app.startForegroundService(any()) } returns ComponentName("test", "service")
        val prefs = mockk<PrefsV2>(relaxed = true) {
            every { activeRecordId } answers { selected }
            every { recordedRecordId } answers { recorded }
            every { settingAudioSource } returns AudioSource.MIC
            every { askToRenameAfterRecordingStopped } answers { renameAfter }
        }
        every { audio.bluetoothMicState } returns MutableStateFlow(BluetoothMicState())
        coEvery { records.getActiveRecord() } answers { current }
        coEvery { records.getRecord(any()) } answers { row(firstArg()) }
        mockkStatic(ContextCompat::class)
        every { ContextCompat.startForegroundService(any(), any()) } answers {
            decodeStarts += secondArg<Intent>(); ComponentName("test", "decoder")
        }
        vm = HomeViewModel(records, mockk(relaxed = true), prefs, PlaybackController(mockk<PlayerContractNew.Player>(relaxed = true)),
            audio, mockk(relaxed = true), dispatcher, dispatcher, app, recordingOwnership = ownership)
        store.put("home", vm)
    }
    @After fun close() { store.clear(); Dispatchers.resetMain(); unmockkAll() }
    private fun connectRecording(updates: MutableStateFlow<RecordingServiceState>) {
        val service = mockk<AudioRecordingService>(relaxed = true) {
            every { recordingState } returns updates
            every { event } returns MutableSharedFlow()
        }
        val binder = mockk<AudioRecordingService.ServiceBinder> { every { getService() } returns service }
        connections[1].onServiceConnected(ComponentName("test", "recorder"), binder)
    }
    private fun connectDecoder() {
        val service = mockk<WaveformDecodeService>(relaxed = true) {
            every { hasPendingDecode(any()) } answers { firstArg<Long>() in pendingDecodes }
            every { setDecodeListener(any()) } answers { listener = firstArg(); Unit }
        }
        val binder = mockk<WaveformDecodeService.LocalBinder> { every { getService() } returns service }
        connections[2].onServiceConnected(ComponentName("test", "decoder"), binder)
    }
    private fun external() { current = row(1).copy(path = "content://fixture/audio.wav", amps = intArrayOf(), isWaveformProcessed = false) }
    private fun progress() = RecordingServiceState(recordingState = RecordingState.PROGRESS, recordId = 42,
        durationMills = 20, amplitudes = intArrayOf(1, 2), totalSampleCount = 2, widthScale = 0.1f)

    private fun superseded(old: Record?) = runTest(dispatcher) {
        val late = CompletableDeferred<Record?>()
        var count = 0
        coEvery { records.getActiveRecord() } coAnswers { if (count++ == 0) late.await() else current }
        vm.onStart(); runCurrent()
        selected = 2; current = row(2)
        vm.onStart(); runCurrent()
        late.complete(old); runCurrent()
        assertEquals(2L, vm.state.value.recordId)
        assertEquals("record2", vm.state.value.recordName)
        assertEquals("note2", vm.state.value.recordDescription)
    }
    @Test fun anOldRecordQueryCannotReplaceANewerSelection() = superseded(row(1))
    @Test fun anOldEmptyQueryCannotClearANewerSelection() = superseded(null)

    @Test fun aLateLibraryReadCannotOverwriteARecordingOrItsNextProgress() = runTest(dispatcher) {
        val late = CompletableDeferred<Record?>()
        coEvery { records.getActiveRecord() } coAnswers { late.await() }
        vm.onStart(); runCurrent()
        selected = -1; recorded = 42
        val updates = MutableStateFlow(progress())
        connectRecording(updates); runCurrent()
        late.complete(row(1)); runCurrent()
        assertEquals(BottomBarState.RECORDING, vm.state.value.bottomBarState)
        assertEquals(ApplicationProvider.getApplicationContext<Application>().getString(R.string.recording_progress), vm.state.value.recordName)
        assertEquals(20L, vm.state.value.waveformState.durationMills)
        updates.value = progress().copy(durationMills = 40); runCurrent()
        assertEquals(40L, vm.state.value.waveformState.durationMills)
        assertFalse(vm.state.value.isShowLoadingProgress)
    }
    @Test fun slowRecordingMetadataCannotBlockPauseStopOrPublishAfterStop() = runTest(dispatcher) {
        current = null; selected = -1; recorded = 42
        val late = CompletableDeferred<Record?>()
        coEvery { records.getRecord(42) } coAnswers { withContext(NonCancellable) { late.await() } }
        vm.onStart()
        val updates = MutableStateFlow(progress())
        connectRecording(updates); runCurrent()
        updates.value = progress().copy(recordingState = RecordingState.PAUSED); runCurrent()
        assertEquals(BottomBarState.PAUSED, vm.state.value.bottomBarState)
        recorded = -1
        updates.value = RecordingServiceState(); runCurrent()
        assertEquals(BottomBarState.READY_TO_START_RECORDING, vm.state.value.bottomBarState)
        late.complete(row(42)); runCurrent()
        assertEquals("", vm.state.value.recordInfo)
        assertEquals(0L, vm.state.value.waveformState.durationMills)
    }
    @Test fun idleAfterFinalizationLoadsTheSavedFile() = runTest(dispatcher) {
        current = null; selected = -1; recorded = 42
        vm.onStart()
        val updates = MutableStateFlow(progress())
        connectRecording(updates); runCurrent()
        updates.value = progress().copy(recordingState = RecordingState.FINALIZING); runCurrent()
        recorded = -1; selected = 42; current = row(42)
        updates.value = RecordingServiceState(); runCurrent()
        assertEquals(BottomBarState.READY_TO_START_RECORDING, vm.state.value.bottomBarState)
        assertEquals(42L, vm.state.value.recordId)
        assertEquals("record42", vm.state.value.recordName)
        assertEquals(6000L, vm.state.value.waveformState.durationMills)
    }
    @Test fun aLateCompletionPromptCannotStealANewerSelection() = runTest(dispatcher) {
        renameAfter = true; selected = 42; current = row(42)
        val late = CompletableDeferred<Record?>()
        coEvery { records.getRecord(42) } coAnswers { late.await() }
        val completion = launch { vm.handleRecordingStopped(42, "record42") }; runCurrent()
        selected = 2; current = row(2)
        vm.onStart(); runCurrent()
        late.complete(row(42)); completion.join(); runCurrent()
        assertEquals(2L, vm.state.value.recordId)
        assertFalse(vm.state.value.showRenameAfterRecordingDialog)
    }
    @Test fun aRefusedWaveformStartCanBeRetriedOnReturningToHome() = runTest(dispatcher) {
        external()
        every { ContextCompat.startForegroundService(any(), any()) } throws IllegalStateException("Synthetic refusal")
        vm.onStart(); runCurrent()
        every { ContextCompat.startForegroundService(any(), any()) } answers { decodeStarts += secondArg<Intent>(); ComponentName("test", "decoder") }
        vm.onAction(HomeScreenAction.OnStopHomeScreen)
        vm.onStart(); runCurrent()
        assertEquals(1, decodeStarts.size)
        coVerify(exactly = 2) { records.getActiveRecord() }
    }
    @Test fun decodeFailureDoesNotCreateARetryLoopButANewVisitRetries() = runTest(dispatcher) {
        external(); vm.onStart(); runCurrent(); connectDecoder()
        listener!!.onFinishProcessing(1, intArrayOf()); runCurrent()
        assertEquals(1, decodeStarts.size)
        vm.onStart(); runCurrent()
        assertEquals(2, decodeStarts.size)
    }
    @Test fun returningHomeDoesNotDuplicateAnAlreadyOwnedDecode() = runTest(dispatcher) {
        external(); vm.onStart(); runCurrent(); connectDecoder(); pendingDecodes += 1
        vm.onStart(); runCurrent()
        assertEquals(1, decodeStarts.size)
        pendingDecodes.clear(); listener!!.onFinishProcessing(1, intArrayOf()); runCurrent()
        vm.onStart(); runCurrent()
        assertEquals(2, decodeStarts.size)
    }
    @Test fun publishingAWaveformPreservesPlaybackPositionZoomAndMarkers() = runTest(dispatcher) {
        external(); vm.onStart(); runCurrent(); connectDecoder()
        vm.selectPlaybackRange(current!!.path, 500, 3500)
        vm.setPlaybackViewport(2300, 2f)
        current = current!!.copy(isWaveformProcessed = true, amps = intArrayOf(10, 100))
        listener!!.onFinishProcessing(1, current!!.amps); runCurrent()
        assertEquals(2300L, vm.state.value.waveformState.progressMills)
        assertEquals(2f, vm.state.value.playbackZoom, 0f)
        assertEquals(500L, vm.state.value.playbackInterval!!.a)
        assertEquals(3500L, vm.state.value.playbackInterval!!.b)
    }
    @Test fun aDescriptionDialogKeepsItsOriginalTargetWhileSelectionChanges() = runTest(dispatcher) {
        vm.onStart(); runCurrent(); vm.showDescriptionDialog()
        selected = 2; current = row(2)
        vm.onStart(); runCurrent()
        coEvery { records.updateRecordDescription(1, "new note1", false) } returns true
        vm.saveActiveRecordDescription("new note1", false); runCurrent()
        coVerify(exactly = 1) { records.updateRecordDescription(1, "new note1", false) }
        coVerify(exactly = 0) { records.updateRecordDescription(2, any(), any()) }
        assertEquals("note2", vm.state.value.recordDescription)
    }
    @Test fun failedActiveRecordLoadingCanRetryWithoutAStuckSpinner() = runTest(dispatcher) {
        coEvery { records.getActiveRecord() } throws java.io.IOException("Synthetic read failure")
        vm.onStart(); runCurrent()
        assertFalse(vm.state.value.isShowLoadingProgress)
        coEvery { records.getActiveRecord() } returns row(1)
        vm.onStart(); runCurrent()
        assertEquals(1L, vm.state.value.recordId)
    }
    @Test fun aCaptureBeforeBindingInvalidatesOldLoadsAndPreservesBluetoothRouting() = runTest(dispatcher) {
        val late = CompletableDeferred<Record?>()
        coEvery { records.getActiveRecord() } coAnswers { late.await() }
        vm.onStart(); runCurrent()
        ownership.begin(this)
        late.complete(row(1)); runCurrent()
        assertNotEquals("record1", vm.state.value.recordName)
        store.clear()
        verify(exactly = 1) { audio.unregister() }
        verify(exactly = 0) { audio.release() }
        ownership.end(this)
    }
    @Test fun ownershipReleaseRefreshesEvenIfIdleWasDeliveredBeforeTheRelease() = runTest(dispatcher) {
        ownership.begin(this)
        current = null; selected = -1; recorded = 42
        vm.onStart()
        val updates = MutableStateFlow(progress())
        connectRecording(updates); runCurrent()
        recorded = -1; selected = 42; current = row(42)
        updates.value = RecordingServiceState(); runCurrent()
        ownership.end(this); runCurrent()
        assertEquals("record42", vm.state.value.recordName)
        assertEquals(42L, vm.state.value.recordId)
    }
}
