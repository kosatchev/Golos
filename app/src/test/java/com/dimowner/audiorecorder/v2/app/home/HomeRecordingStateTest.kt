package com.dimowner.audiorecorder.v2.app.home

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.util.AudioManagerHelper
import com.dimowner.audiorecorder.util.BluetoothMicState
import com.dimowner.audiorecorder.v2.audio.*
import com.dimowner.audiorecorder.v2.data.PrefsV2
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
class HomeRecordingStateTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val updates = MutableStateFlow(RecordingServiceState())
    private var keepScreenOn = true
    private lateinit var application: Application
    private lateinit var vm: HomeViewModel

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        application = ApplicationProvider.getApplicationContext()
        val prefs = mockk<PrefsV2>(relaxed = true)
        every { prefs.recordedRecordId } returns 42L
        every { prefs.isKeepScreenOn } answers { keepScreenOn }
        val audio = mockk<AudioManagerHelper>(relaxed = true)
        every { audio.bluetoothMicState } returns MutableStateFlow(BluetoothMicState())
        val service = mockk<AudioRecordingService>(relaxed = true)
        every { service.recordingState } returns updates
        vm = HomeViewModel(mockk(relaxed = true), mockk(relaxed = true), prefs,
            PlaybackController(mockk<PlayerContractNew.Player>(relaxed = true)), audio,
            mockk(relaxed = true), dispatcher, dispatcher, application)
        store.put("home", vm)
        HomeViewModel::class.java.getDeclaredMethod("subscribeRecordingServiceState", AudioRecordingService::class.java)
            .apply { isAccessible = true }.invoke(vm, service)
        dispatcher.scheduler.runCurrent()
    }
    @After fun close() { store.clear(); Dispatchers.resetMain() }

    private fun progress(id: Long = 42, duration: Long = 20) = RecordingServiceState(
        recordingState = RecordingState.PROGRESS, recordId = id, durationMills = duration,
        amplitudes = intArrayOf(1, 2), totalSampleCount = 2, widthScale = 0.1f)
    private fun emit(state: RecordingServiceState) { updates.value = state; dispatcher.scheduler.runCurrent() }
    private fun assertRecording() {
        assertEquals(application.getString(R.string.recording_progress), vm.state.value.recordName)
        assertEquals(BottomBarState.RECORDING, vm.state.value.bottomBarState)
        assertTrue(vm.state.value.keepScreenOn)
        assertTrue(vm.state.value.waveformState.isRecording)
        assertArrayEquals(intArrayOf(1, 2), vm.state.value.waveformState.waveformData)
    }

    @Test fun conflatedStartAfterStartingInitializesRecordingUi() {
        emit(RecordingServiceState(recordingState = RecordingState.STARTING))
        updates.value = RecordingServiceState(recordingState = RecordingState.STARTED, recordId = 42)
        emit(progress()) // STARTED has not been delivered to the collector.
        assertRecording()
    }
    @Test fun attachingToProgressInitializesRecordingUi() {
        emit(progress())
        assertRecording()
    }
    @Test fun aNewPartInitializesEvenIfStartingAndStartedAreBothConflated() {
        keepScreenOn = false
        emit(progress())
        assertFalse(vm.state.value.keepScreenOn)
        keepScreenOn = true
        emit(progress(id = 43))
        assertRecording()
    }
    @Test fun repeatedProgressDoesNotReinitializeTheSameRecording() {
        emit(progress())
        keepScreenOn = false
        emit(progress(duration = 40))
        assertRecording()
    }
    @Test fun aConflatedResumeRestoresTheRecordingHeaderAndScreenPreference() {
        emit(progress())
        emit(progress().copy(recordingState = RecordingState.PAUSED))
        assertFalse(vm.state.value.keepScreenOn)
        emit(progress(duration = 40))
        assertRecording()
    }
}
