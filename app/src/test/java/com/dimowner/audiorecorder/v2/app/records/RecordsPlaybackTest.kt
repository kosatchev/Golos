package com.dimowner.audiorecorder.v2.app.records

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.v2.data.PrefsV2
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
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
class RecordsPlaybackTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val collector = CoroutineScope(SupervisorJob() + dispatcher)
    private val player = mockk<PlayerContractNew.Player>(relaxed = true)
    private val prefs = mockk<PrefsV2>(relaxed = true)
    private val events = mutableListOf<RecordsScreenEvent?>()
    private lateinit var vm: RecordsViewModel
    private fun record(id: Long) = RecordListItem(id, "Recording $id", "", "0:01", 0, false)

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        var activeId = -1L
        every { prefs.activeRecordId } answers { activeId }
        every { prefs.activeRecordId = any() } answers { activeId = firstArg() }
        vm = RecordsViewModel(mockk(relaxed = true), prefs, player, mockk(relaxed = true),
            mockk(relaxed = true), dispatcher, dispatcher, ApplicationProvider.getApplicationContext<Application>(), savedStateHandle = androidx.lifecycle.SavedStateHandle())
        collector.launch { vm.event.collect { events += it } }
    }

    @After fun cleanup() {
        vm.viewModelScope.cancel()
        collector.cancel()
        Dispatchers.resetMain()
    }

    @Test fun selectingNameDoesNotStartPlaybackOrOpenPanel() {
        vm.onAction(RecordsScreenAction.OnItemSelect(record(1)))
        dispatcher.scheduler.runCurrent()
        assertEquals(1L, vm.state.value.singleSelectedRecordId)
        assertEquals(-1L, prefs.activeRecordId)
        assertFalse(vm.state.value.showRecordPlaybackPanel)
        assertTrue(events.isEmpty())
        verify(exactly = 0) { player.play(any()); player.unpause(); player.pause(); player.stop() }
    }

    @Test fun playOpensPanelAndRequestsPlaybackOfTheSelectedRecording() {
        vm.onAction(RecordsScreenAction.OnItemSelect(record(1)))
        vm.onAction(RecordsScreenAction.PlayRecord(record(2)))
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.showRecordPlaybackPanel)
        assertEquals(2L, prefs.activeRecordId)
        assertEquals(1L, vm.state.value.singleSelectedRecordId)
        assertEquals(2L, (events.last() as RecordsScreenEvent.StartPlayback).recordId)
        verify(exactly = 0) { player.pause() }
    }

    @Test fun stopClosesPanelAndStopsRatherThanPauses() {
        vm.onAction(RecordsScreenAction.PlayRecord(record(2)))
        vm.onAction(RecordsScreenAction.StopRecordPlayback)
        dispatcher.scheduler.runCurrent()
        assertFalse(vm.state.value.showRecordPlaybackPanel)
        assertTrue(events.last() is RecordsScreenEvent.StopPlayback)
        verify(atLeast = 1) { player.stop() }
        verify(exactly = 0) { player.pause() }
    }

    @Test fun selectingAnotherNameDoesNotChangePlaybackOrCloseThePanel() {
        vm.onAction(RecordsScreenAction.PlayRecord(record(1)))
        clearMocks(player, answers = false)
        vm.onAction(RecordsScreenAction.OnItemSelect(record(2)))
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.showRecordPlaybackPanel)
        assertEquals(1L, vm.state.value.activeRecord!!.recordId)
        assertEquals(1L, prefs.activeRecordId)
        assertEquals(2L, vm.state.value.singleSelectedRecordId)
        assertEquals(listOf(1L), events.filterIsInstance<RecordsScreenEvent.StartPlayback>().map { it.recordId })
        assertTrue(events.none { it is RecordsScreenEvent.StopPlayback })
        verify(exactly = 0) { player.play(any()); player.unpause(); player.pause(); player.stop() }
    }

    @Test fun consecutivePlayRequestsRemainDistinctObservableEvents() {
        vm.onAction(RecordsScreenAction.PlayRecord(record(1)))
        vm.onAction(RecordsScreenAction.PlayRecord(record(2)))
        dispatcher.scheduler.runCurrent()
        val starts = events.filterIsInstance<RecordsScreenEvent.StartPlayback>()
        assertEquals(listOf(1L, 2L), starts.map { it.recordId })
        assertNotSame(starts[0], starts[1])
    }

    @Test fun tappingSelectedNameAgainClearsItsHighlight() {
        vm.onAction(RecordsScreenAction.PlayRecord(record(9)))
        vm.onAction(RecordsScreenAction.OnItemSelect(record(1)))
        assertEquals(1L, vm.state.value.singleSelectedRecordId)
        vm.onAction(RecordsScreenAction.OnItemSelect(record(1)))
        assertNull(vm.state.value.singleSelectedRecordId)
        assertTrue(vm.state.value.selectedRecords.isEmpty())
        assertEquals(9L, vm.state.value.activeRecord!!.recordId)
        assertTrue(vm.state.value.showRecordPlaybackPanel)
    }

    @Test fun longPressClearsEarlierSingleSelectionAndSelectsOnlyThePressedRecord() {
        vm.onAction(RecordsScreenAction.PlayRecord(record(9)))
        clearMocks(player, answers = false)
        vm.onAction(RecordsScreenAction.OnItemSelect(record(1)))
        vm.onAction(RecordsScreenAction.MultiSelectAddItem(record(2)))
        assertNull(vm.state.value.singleSelectedRecordId)
        assertEquals(listOf(2L), vm.state.value.selectedRecords.map { it.recordId })
        // The player target must no longer cause a second highlighted row.
        assertEquals(9L, vm.state.value.activeRecord!!.recordId)
        assertTrue(vm.state.value.showRecordPlaybackPanel)
        verify(exactly = 0) { player.play(any()); player.unpause(); player.pause(); player.stop() }
    }

    @Test fun tapRemovesLongPressedSelectionWithoutRestoringEarlierHighlight() {
        vm.onAction(RecordsScreenAction.OnItemSelect(record(1)))
        vm.onAction(RecordsScreenAction.MultiSelectAddItem(record(2)))
        vm.onAction(RecordsScreenAction.OnItemSelect(record(2)))
        assertTrue(vm.state.value.selectedRecords.isEmpty())
        assertNull(vm.state.value.singleSelectedRecordId)
    }

    @Test fun repeatedLongPressRemovesTheCurrentRecordFromSelection() {
        vm.onAction(RecordsScreenAction.MultiSelectAddItem(record(1)))
        vm.onAction(RecordsScreenAction.MultiSelectAddItem(record(1)))
        assertTrue(vm.state.value.selectedRecords.isEmpty())
        assertNull(vm.state.value.singleSelectedRecordId)
    }

    @Test fun selectionToggleUsesRecordIdAfterItsMetadataChanges() {
        vm.onAction(RecordsScreenAction.MultiSelectAddItem(record(1)))
        vm.onAction(RecordsScreenAction.MultiSelectAddItem(record(1).copy(name = "Renamed", isBookmarked = true)))
        assertTrue(vm.state.value.selectedRecords.isEmpty())
    }

    @Test fun cancellingGroupSelectionDoesNotRestoreSingleHighlight() {
        vm.onAction(RecordsScreenAction.OnItemSelect(record(1)))
        vm.onAction(RecordsScreenAction.MultiSelectAddItem(record(2)))
        vm.onAction(RecordsScreenAction.MultiSelectCancel)
        assertTrue(vm.state.value.selectedRecords.isEmpty())
        assertNull(vm.state.value.singleSelectedRecordId)
    }
}
