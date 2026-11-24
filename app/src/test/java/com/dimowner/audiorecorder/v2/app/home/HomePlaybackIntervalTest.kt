package com.dimowner.audiorecorder.v2.app.home

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.util.AudioManagerHelper
import com.dimowner.audiorecorder.util.BluetoothMicState
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.RecordsDataSource
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.data.model.AudioSource
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class HomePlaybackIntervalTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val records = mockk<RecordsDataSource>(relaxed = true)
    private val prefs = mockk<PrefsV2>(relaxed = true)
    private val player = mockk<PlayerContractNew.Player>(relaxed = true)
    private val audio = mockk<AudioManagerHelper>(relaxed = true)
    private val callback = slot<PlayerContractNew.PlayerCallback>()
    private lateinit var vm: HomeViewModel
    private var current = record(1)
    private fun record(id: Long) = Record(id, "test$id", 6000, 0, 0, Long.MAX_VALUE, "/tmp/player-test-$id.wav", "wav",
        10000, 8000, 1, 128000, false, true, false, intArrayOf(10, 100, 181), "")
    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        every { prefs.recordedRecordId } returns -1
        every { prefs.settingAudioSource } returns AudioSource.MIC
        every { audio.bluetoothMicState } returns MutableStateFlow(BluetoothMicState())
        every { player.addPlayerCallback(capture(callback)) } just Runs
        coEvery { records.getActiveRecord() } answers { current }
        vm = HomeViewModel(records, mockk(relaxed = true), prefs, player, audio, mockk(relaxed = true),
            dispatcher, dispatcher, ApplicationProvider.getApplicationContext<Application>())
        vm.onStart(); dispatcher.scheduler.runCurrent()
    }
    @After fun cleanup() { vm.viewModelScope.cancel(); Dispatchers.resetMain() }
    @Test fun markersAreHiddenUntilTapAndResetPreservesRepeat() {
        assertFalse(vm.state.value.playbackInterval!!.hasMarkers)
        vm.setPlaybackMarker(1000, true, true)
        assertEquals(1000L, vm.state.value.waveformState.progressMills)
        assertEquals(1000L, vm.state.value.playbackInterval!!.a)
        assertNull(vm.state.value.playbackInterval!!.b)
        vm.setPlaybackMarker(3000, false, true)
        assertEquals(3000L, vm.state.value.waveformState.progressMills)
        vm.togglePlaybackRepeat(); vm.resetPlaybackMarkers()
        assertFalse(vm.state.value.playbackInterval!!.hasMarkers)
        assertTrue(vm.state.value.playbackInterval!!.repeat)
        verify { player.setPlaybackInterval(match { it != null && it.repeat && it.a == null && it.b == null }) }
    }
    @Test fun stopReturnsToAAndPlayExpandsControlsBeforePlaybackStarts() {
        vm.setPlaybackMarker(1000, true, true)
        vm.setPlaybackMarker(3000, false, true)
        every { player.stop() } answers { callback.captured.onStopPlay() }
        vm.handlePlaybackStopClick()
        dispatcher.scheduler.runCurrent()
        assertEquals(1000L, vm.state.value.waveformState.progressMills)
        vm.onAction(HomeScreenAction.OnPlayClick)
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.showStop)
        verify { player.seek(1000L) }
    }
    @Test fun selectingAnotherSourceClearsMarkersRepeatAndZoom() {
        vm.setPlaybackMarker(1000, true, true); vm.togglePlaybackRepeat()
        vm.setPlaybackViewport(2000, 3f)
        current = record(2)
        vm.onStart(); dispatcher.scheduler.runCurrent()
        assertEquals(current.path, vm.state.value.playbackInterval!!.path)
        assertFalse(vm.state.value.playbackInterval!!.hasMarkers)
        assertFalse(vm.state.value.playbackInterval!!.repeat)
        assertEquals(0f, vm.state.value.playbackZoom)
        assertEquals(0L, vm.state.value.waveformState.progressMills)
    }
}
