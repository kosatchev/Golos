package com.dimowner.audiorecorder.v2.app.home

import android.app.Application
import android.content.ComponentName
import android.content.ServiceConnection
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.util.AudioManagerHelper
import com.dimowner.audiorecorder.util.BluetoothMicState
import com.dimowner.audiorecorder.v2.audio.*
import com.dimowner.audiorecorder.v2.data.*
import com.dimowner.audiorecorder.v2.data.model.Record
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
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
class HomeRecoveryTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val connections = mutableListOf<ServiceConnection>()
    private val records = mockk<RecordsDataSource>(relaxed = true)
    private val serviceState = MutableStateFlow(RecordingServiceState())
    private val service = mockk<AudioRecordingService>(relaxed = true)
    private val store = ViewModelStore()
    private lateinit var vm: HomeViewModel
    private lateinit var prefs: PrefsV2Impl
    private val broken = Record(42, "Interrupted", 0, 0, 0, Long.MAX_VALUE, "/recovery.wav", "wav",
        100, 8000, 1, 0, false, false, false, intArrayOf(), "")

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Application>()
        val app = spyk(context)
        every { app.applicationContext } returns app
        every { app.bindService(any(), capture(connections), any<Int>()) } returns true
        every { app.unbindService(any()) } just Runs
        prefs = PrefsV2Impl(context)
        prefs.fullPreferenceReset()
        prefs.recordedRecordId = broken.id
        resetRecordingSessionAfterProcessStart(prefs)
        val audio = mockk<AudioManagerHelper>(relaxed = true)
        every { audio.bluetoothMicState } returns MutableStateFlow(BluetoothMicState())
        every { service.recordingState } returns serviceState
        every { service.event } returns MutableSharedFlow()
        coEvery { records.getActiveRecord() } returns null
        coEvery { records.getBrokenRecords() } returns listOf(broken)
        vm = HomeViewModel(records, mockk(relaxed = true), prefs,
            PlaybackController(mockk<PlayerContractNew.Player>(relaxed = true)), audio,
            mockk(relaxed = true), dispatcher, dispatcher, app)
        store.put("home", vm)
    }
    @After fun cleanup() { store.clear(); Dispatchers.resetMain(); unmockkAll() }

    private fun connect() {
        val binder = mockk<AudioRecordingService.ServiceBinder>()
        every { binder.getService() } returns service
        connections[1].onServiceConnected(ComponentName("test", "recorder"), binder)
        dispatcher.scheduler.runCurrent()
    }

    @Test fun idleBindingFindsInterruptedAudioEvenAfterTheStaleMarkerWasCleared() {
        vm.onStart()
        assertFalse(vm.state.value.showBrokenRecordDialog)
        connect()
        assertTrue(vm.state.value.showBrokenRecordDialog)
        assertEquals(broken.id, vm.state.value.brokenRecord!!.id)
        assertEquals(-1L, prefs.recordedRecordId)
    }

    @Test fun aWidgetCaptureIsProtectedWhileTheBindingIsPendingAndAfterItConnects() {
        prefs.recordedRecordId = broken.id
        vm.onStart()
        assertFalse(vm.state.value.showBrokenRecordDialog)
        coVerify(exactly = 0) { records.getBrokenRecords() }
        serviceState.value = RecordingServiceState(recordingState = RecordingState.STARTING)
        connect()
        assertFalse(vm.state.value.showBrokenRecordDialog)
        assertEquals(broken.id, prefs.recordedRecordId)
    }

    @Test fun startingARecordingDuringRecoveryLookupSuppressesTheStaleDialog() {
        val rows = CompletableDeferred<List<Record>>()
        coEvery { records.getBrokenRecords() } coAnswers { rows.await() }
        connect()
        serviceState.value = RecordingServiceState(recordingState = RecordingState.STARTING)
        prefs.recordedRecordId = broken.id
        rows.complete(listOf(broken))
        dispatcher.scheduler.runCurrent()
        assertFalse(vm.state.value.showBrokenRecordDialog)
        assertEquals(broken.id, prefs.recordedRecordId)
    }
}
