package com.dimowner.audiorecorder.v2.app.home

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.audio.player.AudioPlaybackService
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.util.AudioManagerHelper
import com.dimowner.audiorecorder.util.BluetoothMicState
import com.dimowner.audiorecorder.v2.audio.*
import com.dimowner.audiorecorder.v2.data.*
import com.dimowner.audiorecorder.v2.data.model.*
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
class HomePlaybackStartTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val records = mockk<RecordsDataSource>(relaxed = true)
    private val engine = mockk<PlayerContractNew.Player>(relaxed = true)
    private val controller = PlaybackController(engine)
    private val starts = mutableListOf<Intent>()
    private val bindings = mutableListOf<ServiceConnection>()
    private var activeId = 1L
    private var recordedId = -1L
    private lateinit var vm: HomeViewModel
    private fun row() = Record(1, "old", 6000, 1, 1, Long.MAX_VALUE, "/old.wav", "wav",
        10000, 8000, 1, 0, false, true, false, intArrayOf(), "")

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        val app = spyk(ApplicationProvider.getApplicationContext<Application>())
        every { app.applicationContext } returns app
        every { app.bindService(any(), capture(bindings), any<Int>()) } returns true
        every { app.unbindService(any()) } just Runs
        every { app.startForegroundService(any()) } answers {
            firstArg<Intent>().also { starts += it }.component!!
        }
        val prefs = mockk<PrefsV2>(relaxed = true) {
            every { activeRecordId } answers { activeId }
            every { recordedRecordId } answers { recordedId }
            every { settingAudioSource } returns AudioSource.MIC
        }
        val helper = mockk<AudioManagerHelper>(relaxed = true) {
            every { bluetoothMicState } returns MutableStateFlow(BluetoothMicState())
        }
        vm = HomeViewModel(records, mockk(relaxed = true), prefs,
            controller, helper,
            mockk(relaxed = true), dispatcher, dispatcher, app)
    }
    @After fun cleanup() { vm.viewModelScope.cancel(); Dispatchers.resetMain(); unmockkAll() }

    private fun delayedPlay(): CompletableDeferred<Record?> {
        val lookup = CompletableDeferred<Record?>()
        coEvery { records.getActiveRecord() } coAnswers { lookup.await() }
        vm.onAction(HomeScreenAction.OnPlayClick)
        assertTrue(starts.isEmpty())
        return lookup
    }

    @Test fun startingRecordingCancelsAnEarlierPlaybackLookup() = runTest(dispatcher) {
        val lookup = delayedPlay()
        vm.handleStartRecordingClick()
        lookup.complete(row()); runCurrent()
        assertEquals(listOf(AudioRecordingService::class.java.name), starts.map { it.component!!.className })
    }

    @Test fun aRecordingStartedElsewhereRejectsTheDelayedPlay() = runTest(dispatcher) {
        val lookup = delayedPlay()
        recordedId = 42L
        lookup.complete(row()); runCurrent()
        assertTrue(starts.isEmpty())
    }

    @Test fun switchingTheActiveRecordRejectsTheDelayedPlay() = runTest(dispatcher) {
        val lookup = delayedPlay()
        activeId = 2L
        lookup.complete(row()); runCurrent()
        assertTrue(starts.isEmpty())
    }

    @Test fun recorderStartupRejectsPlayBeforeItsRecordIdHasBeenAssigned() = runTest(dispatcher) {
        val lookup = delayedPlay()
        val service = mockk<AudioRecordingService>(relaxed = true) {
            every { recordingState } returns MutableStateFlow(RecordingServiceState(recordingState = RecordingState.STARTING))
            every { event } returns MutableSharedFlow()
        }
        val binder = mockk<AudioRecordingService.ServiceBinder> { every { getService() } returns service }
        bindings[1].onServiceConnected(ComponentName("test", "recorder"), binder)
        assertEquals(BottomBarState.FINALIZING, vm.state.value.bottomBarState)
        lookup.complete(row()); runCurrent()
        assertTrue(starts.isEmpty())
    }

    @Test fun anUnchangedIdleRequestStillStartsPlayback() = runTest(dispatcher) {
        coEvery { records.getActiveRecord() } returns row()
        vm.onAction(HomeScreenAction.OnPlayClick); runCurrent()
        assertEquals(listOf(AudioPlaybackService::class.java.name), starts.map { it.component!!.className })
    }

    private suspend fun submitPlay(): Intent {
        coEvery { records.getActiveRecord() } returns row()
        vm.handlePlayClick()
        return starts.last()
    }
    private fun deliver(vararg intents: Intent, before: () -> Unit = {}) {
        val service = org.robolectric.Robolectric.buildService(AudioPlaybackService::class.java).get()
        service.audioPlayer = controller
        try { before(); intents.forEachIndexed { index, intent -> service.onStartCommand(intent, 0, index + 1) }
        } finally { service.onDestroy() }
    }
    @Test fun stopRejectsAnAlreadySubmittedPlaybackCommand() = runTest(dispatcher) {
        val intent = submitPlay()
        vm.handlePlaybackStopClick()
        deliver(intent)
        verify(exactly = 0) { engine.play(any()) }
    }
    @Test fun pauseRejectsAnAlreadySubmittedPlaybackCommand() = runTest(dispatcher) {
        val intent = submitPlay()
        vm.handlePlaybackPauseClick()
        deliver(intent)
        verify(exactly = 0) { engine.play(any()) }
    }
    @Test fun onlyTheLatestCommandStartsAndItCannotBeReplayed() = runTest(dispatcher) {
        val first = submitPlay()
        val second = submitPlay()
        deliver(first, second, second, first)
        verify(exactly = 1) { engine.play("/old.wav") }
    }
    @Test fun recordingStopInvalidatesSubmittedPlaybackEvenWithoutTheHomeScreen() = runTest(dispatcher) {
        val intent = submitPlay()
        deliver(intent) { controller.stop() }
        verify(exactly = 0) { engine.play(any()) }
    }
    @Test fun anUncancelledSubmittedCommandStillStarts() = runTest(dispatcher) {
        deliver(submitPlay())
        verify(exactly = 1) { engine.play("/old.wav") }
    }
    @Test fun anOldCommandDoesNotStopTheNewTrackWhileItPrepares() = runTest(dispatcher) {
        val first = submitPlay()
        val second = submitPlay()
        val service = org.robolectric.Robolectric.buildService(AudioPlaybackService::class.java).get()
        service.audioPlayer = controller
        try {
            service.onStartCommand(second, 0, 2)
            service.onStartCommand(first, 0, 3)
            assertFalse(org.robolectric.Shadows.shadowOf(service).isStoppedBySelf)
            verify(exactly = 1) { engine.play("/old.wav") }
        } finally { service.onDestroy() }
    }
    @Test fun commandsFromAnEarlierProcessCannotStartInANewController() = runTest(dispatcher) {
        val intent = submitPlay()
        val service = org.robolectric.Robolectric.buildService(AudioPlaybackService::class.java).get()
        service.audioPlayer = PlaybackController(engine)
        try {
            service.onStartCommand(intent, 0, 1)
            verify(exactly = 0) { engine.play(any()) }
        } finally { service.onDestroy() }
    }
}
