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
    private lateinit var controller: com.dimowner.audiorecorder.v2.audio.PlaybackController
    private lateinit var vm: HomeViewModel
    private var current = record(1)
    private fun record(id: Long) = Record(id, "test$id", 6000, 0, 0, Long.MAX_VALUE, "/tmp/player-test-$id.wav", "wav",
        10000, 8000, 1, 128000, false, true, false, intArrayOf(10, 100, 181), "")
    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        every { prefs.recordedRecordId } returns -1
        every { prefs.activeRecordId } answers { current.id }
        every { prefs.settingAudioSource } returns AudioSource.MIC
        every { audio.bluetoothMicState } returns MutableStateFlow(BluetoothMicState())
        every { player.addPlayerCallback(capture(callback)) } just Runs
        coEvery { records.getActiveRecord() } answers { current }
        coEvery { records.getRecord(any()) } answers { current.takeIf { it.id == firstArg<Long>() } }
        controller = com.dimowner.audiorecorder.v2.audio.PlaybackController(player)
        vm = HomeViewModel(records, mockk(relaxed = true), prefs, controller, audio, mockk(relaxed = true),
            dispatcher, dispatcher, ApplicationProvider.getApplicationContext<Application>())
        vm.onStart(); dispatcher.scheduler.runCurrent()
    }
    @After fun cleanup() { vm.viewModelScope.cancel(); Dispatchers.resetMain() }
    @Test fun failedDescriptionSaveLeavesTheDialogAndDisplayedDescriptionIntact() = runTest(dispatcher) {
        coEvery { records.updateRecordDescription(current.id, "Changed", false) } returns false
        val before = vm.state.value.recordDescription
        vm.showDescriptionDialog()
        vm.saveActiveRecordDescription("Changed", false)
        runCurrent()
        assertTrue(vm.state.value.showDescriptionDialog)
        assertEquals(before, vm.state.value.recordDescription)
    }
    @Test fun recreatedHomeImmediatelyRendersAlreadyPlayingController() = runTest(dispatcher) {
        controller.play(current.path)
        callback.captured.onStartPlay()
        callback.captured.onPlayProgress(2400)
        vm.viewModelScope.cancel()
        vm = HomeViewModel(records, mockk(relaxed = true), prefs, controller, audio, mockk(relaxed = true),
            dispatcher, dispatcher, ApplicationProvider.getApplicationContext<Application>())
        runCurrent()
        assertTrue(vm.state.value.showPause)
        assertTrue(vm.state.value.showStop)
        assertEquals(2400L, vm.state.value.waveformState.progressMills)
    }
    @Test fun finishingRecordingBindsItsIdentityAndDismissRefreshesItsTransferredPath() = runTest(dispatcher) {
        current = record(42)
        every { prefs.askToRenameAfterRecordingStopped } returns true
        coEvery { records.getRecord(42) } answers { current }
        vm.handleRecordingStopped(42, current.name)
        assertEquals(42L, vm.state.value.recordId)
        assertEquals(42L, vm.state.value.renameAfterRecordingId)
        assertTrue(vm.state.value.showRenameAfterRecordingDialog)
        current = current.copy(path = "content://library/moved.wav")
        vm.onAction(HomeScreenAction.DismissRenameAfterRecordingDialog(false))
        runCurrent()
        assertFalse(vm.state.value.showRenameAfterRecordingDialog)
        assertEquals(current.path, vm.state.value.recordPath)
        assertEquals(current.id, vm.state.value.recordId)
    }
    @Test fun deleteInTheRecordingDialogTargetsTheNewRecordAndCanOnlyRunOnce() = runTest(dispatcher) {
        current = record(42)
        every { prefs.askToRenameAfterRecordingStopped } returns true
        coEvery { records.getRecord(42) } returns current
        coEvery { records.moveRecordToRecycle(42) } returns true
        vm.handleRecordingStopped(42, current.name)
        current = record(1) // A changed active preference must not redirect the destructive action.
        vm.onAction(HomeScreenAction.DiscardNewRecording)
        vm.onAction(HomeScreenAction.DiscardNewRecording)
        runCurrent()
        coVerify(exactly = 1) { records.moveRecordToRecycle(42) }
        coVerify(exactly = 0) { records.moveRecordToRecycle(1) }
        assertFalse(vm.state.value.showRenameAfterRecordingDialog)
        assertEquals(-1L, vm.state.value.renameAfterRecordingId)
    }
    @Test fun savingTheNewRecordingClosesTheDialogOnlyAfterMetadataIsSaved() = runTest(dispatcher) {
        current = record(42).copy(path = "/tmp/test42.wav")
        every { prefs.askToRenameAfterRecordingStopped } returns true
        coEvery { records.getRecord(42) } answers { current }
        coEvery { records.updateRecordDescription(42, any(), any()) } returns false
        vm.handleRecordingStopped(42, current.name)
        vm.onAction(HomeScreenAction.SetRenameAfterRecordingPreference(true))
        assertTrue(vm.state.value.showRenameAfterRecordingDialog)
        vm.onAction(HomeScreenAction.UpdateActiveRecordNameAndDescription(current.name, "note", false))
        runCurrent()
        assertTrue(vm.state.value.showRenameAfterRecordingDialog)
        assertFalse(vm.state.value.isSavingRecording)
        assertEquals(42L, vm.state.value.renameAfterRecordingId)
        coEvery { records.updateRecordDescription(42, "note", false) } returns true
        vm.onAction(HomeScreenAction.UpdateActiveRecordNameAndDescription(current.name, "note", false))
        runCurrent()
        assertFalse(vm.state.value.showRenameAfterRecordingDialog)
        assertFalse(vm.state.value.isSavingRecording)
        assertEquals(-1L, vm.state.value.renameAfterRecordingId)
        coVerify(exactly = 2) { records.updateRecordDescription(42, "note", false) }
        coVerify(exactly = 0) { records.moveRecordToRecycle(any()) }
    }
    @Test fun theFileFlagTogglesIndependentlyOfTemporalBookmarksAndPlaybackBounds() = runTest(dispatcher) {
        coEvery { records.getRecord(any()) } answers { current }
        coEvery { records.setFlag(any(), any()) } coAnswers { current = current.copy(isBookmarked = secondArg()); true }
        vm.setPlaybackMarker(1000, true)
        val bounds = vm.state.value.playbackInterval
        vm.onAction(HomeScreenAction.ToggleFileFlag)
        runCurrent()
        assertTrue(vm.state.value.isBookmarked); assertTrue(current.isBookmarked)
        assertEquals(bounds, vm.state.value.playbackInterval)
        vm.onAction(HomeScreenAction.ToggleFileFlag)
        runCurrent()
        assertFalse(vm.state.value.isBookmarked); assertFalse(current.isBookmarked)
    }

    @Test fun textScrubbingPreviewsPositionWithoutSeekingAudioOnEveryMove() {
        every { player.isPlaying() } returns true
        clearMocks(player, answers = false, recordedCalls = true)
        vm.onAction(HomeScreenAction.OnSeekStart)
        vm.onAction(HomeScreenAction.OnSeekProgress(3400))
        callback.captured.onPlayProgress(4000)
        assertTrue(vm.state.value.isSeek)
        assertEquals(3400L, vm.state.value.waveformState.progressMills)
        verify(exactly = 0) { player.seek(any()) }
        vm.onAction(HomeScreenAction.OnSeekEnd(3500))
        assertFalse(vm.state.value.isSeek)
        assertEquals(3500L, vm.state.value.waveformState.progressMills)
        verify(exactly = 1) { player.seek(3500) }
    }

    @Test fun textScrubbingPreviewsWithoutSeekingAndIgnoresPlaybackTicksUntilRelease() {
        every { player.isPlaying() } returns true
        clearMocks(player, answers = false, recordedCalls = true)
        vm.onAction(HomeScreenAction.OnSeekStart)
        vm.onAction(HomeScreenAction.OnSeekProgress(2200))
        callback.captured.onPlayProgress(3000)
        assertTrue(vm.state.value.isSeek)
        assertEquals(2200L, vm.state.value.waveformState.progressMills)
        verify(exactly = 0) { player.seek(any()) }
        vm.onAction(HomeScreenAction.OnSeekEnd(2400))
        assertFalse(vm.state.value.isSeek)
        assertEquals(2400L, vm.state.value.waveformState.progressMills)
        verify(exactly = 1) { player.seek(2400L) }
    }

    @Test fun releasingTextScrubRespectsABWhilePlaying() {
        vm.setPlaybackMarker(1000, true)
        vm.setPlaybackMarker(3000, false)
        every { player.isPlaying() } returns true
        vm.onAction(HomeScreenAction.OnSeekStart)
        vm.onAction(HomeScreenAction.OnSeekProgress(5000))
        vm.onAction(HomeScreenAction.OnSeekEnd(5000))
        assertFalse(vm.state.value.isSeek)
        assertEquals(3000L, vm.state.value.waveformState.progressMills)
        verify { player.seek(3000L) }
    }

    @Test fun waveformTapsOutsideTheOldRangeChooseTheValidMarker() {
        vm.setPlaybackMarker(1000, true)
        vm.setPlaybackMarker(3000, false)
        vm.setPlaybackMarker(4000, true, moveCursor = true)
        assertEquals(1000L, vm.state.value.playbackInterval!!.a)
        assertEquals(4000L, vm.state.value.playbackInterval!!.b)
        assertEquals(4000L, vm.state.value.waveformState.progressMills)
        vm.setPlaybackMarker(500, false, moveCursor = true)
        assertEquals(500L, vm.state.value.playbackInterval!!.a)
        assertEquals(4000L, vm.state.value.playbackInterval!!.b)
        assertEquals(500L, vm.state.value.waveformState.progressMills)
    }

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

    @Test fun wordSelectionReplacesBothBoundsAtomicallyPausesAndKeepsRepeat() {
        vm.setPlaybackMarker(1000, true)
        vm.setPlaybackMarker(2000, false)
        vm.togglePlaybackRepeat()
        clearMocks(player, answers = false, recordedCalls = true)

        vm.onAction(HomeScreenAction.SelectPlaybackRange(current.path, 3000, 4000))

        val interval = vm.state.value.playbackInterval!!
        assertEquals(3000L, interval.a)
        assertEquals(4000L, interval.b)
        assertTrue(interval.repeat)
        assertFalse(vm.state.value.showPause)
        assertTrue(vm.state.value.showStop)
        verify(exactly = 1) { player.pause() }
        verify(exactly = 1) { player.setPlaybackInterval(interval) }
        verify(exactly = 0) { player.seek(any()) }
    }

    @Test fun wordSelectionRejectsStaleSourceAndInvalidBoundsWithoutChangingPlayback() {
        val before = vm.state.value.playbackInterval
        clearMocks(player, answers = false, recordedCalls = true)
        vm.selectPlaybackRange("another-record.wav", 1000, 2000)
        vm.selectPlaybackRange(current.path, -1, 2000)
        vm.selectPlaybackRange(current.path, 2000, 2000)
        vm.selectPlaybackRange(current.path, 3000, 2000)
        vm.selectPlaybackRange(current.path, 1000, 10001)
        assertEquals(before, vm.state.value.playbackInterval)
        verify(exactly = 0) { player.pause() }
        verify(exactly = 0) { player.setPlaybackInterval(any()) }
    }

    @Test fun pausedSearchCanPreviewOutsideABAndPlayStillStartsInsideTheSelection() {
        vm.setPlaybackMarker(1000, true)
        vm.setPlaybackMarker(3000, false)
        val before = vm.state.value.playbackInterval
        every { player.isPlaying() } returns false
        clearMocks(player, answers = false, recordedCalls = true)

        vm.onAction(HomeScreenAction.SeekToTime(5000))

        assertEquals(5000L, vm.state.value.waveformState.progressMills)
        assertEquals(before, vm.state.value.playbackInterval)
        verify(exactly = 0) { player.seek(any()) }
        verify(exactly = 0) { player.setPlaybackInterval(any()) }

        vm.onAction(HomeScreenAction.OnPlayClick)
        dispatcher.scheduler.runCurrent()
        assertEquals(1000L, vm.state.value.waveformState.progressMills)
        verify { player.seek(1000L) }
        verify { player.setPlaybackInterval(before) }
    }

    @Test fun pausedTextDragOutsideABKeepsPreviewAndInsideABSeeksAudio() {
        vm.setPlaybackMarker(1000, true)
        vm.setPlaybackMarker(3000, false)
        every { player.isPlaying() } returns false
        clearMocks(player, answers = false, recordedCalls = true)
        vm.onAction(HomeScreenAction.OnSeekStart)
        vm.onAction(HomeScreenAction.OnSeekEnd(5000))
        assertEquals(5000L, vm.state.value.waveformState.progressMills)
        assertFalse(vm.state.value.isSeek)
        verify(exactly = 0) { player.seek(any()) }

        vm.onAction(HomeScreenAction.SeekToTime(2000))
        verify(exactly = 1) { player.seek(2000L) }
    }
}
