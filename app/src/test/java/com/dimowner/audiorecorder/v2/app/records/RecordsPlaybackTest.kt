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
            mockk(relaxed = true), dispatcher, dispatcher, ApplicationProvider.getApplicationContext<Application>())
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
        assertEquals(1L, prefs.activeRecordId)
        assertFalse(vm.state.value.showRecordPlaybackPanel)
        assertTrue(events.last() is RecordsScreenEvent.StopPlayback)
        assertTrue(events.none { it is RecordsScreenEvent.StartPlayback })
        verify(exactly = 0) { player.play(any()); player.unpause(); player.pause() }
    }

    @Test fun playOpensPanelAndRequestsPlaybackOfTheSelectedRecording() {
        vm.onAction(RecordsScreenAction.PlayRecord(record(2)))
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.showRecordPlaybackPanel)
        assertEquals(2L, prefs.activeRecordId)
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

    @Test fun selectingAnotherNameClosesPanelWithoutStartingThatRecording() {
        vm.onAction(RecordsScreenAction.PlayRecord(record(1)))
        vm.onAction(RecordsScreenAction.OnItemSelect(record(2)))
        dispatcher.scheduler.runCurrent()
        assertFalse(vm.state.value.showRecordPlaybackPanel)
        assertEquals(2L, vm.state.value.activeRecord!!.recordId)
        assertEquals(listOf(1L), events.filterIsInstance<RecordsScreenEvent.StartPlayback>().map { it.recordId })
        assertTrue(events.last() is RecordsScreenEvent.StopPlayback)
    }

    @Test fun consecutivePlayRequestsRemainDistinctObservableEvents() {
        vm.onAction(RecordsScreenAction.PlayRecord(record(1)))
        vm.onAction(RecordsScreenAction.PlayRecord(record(2)))
        dispatcher.scheduler.runCurrent()
        val starts = events.filterIsInstance<RecordsScreenEvent.StartPlayback>()
        assertEquals(listOf(1L, 2L), starts.map { it.recordId })
        assertNotSame(starts[0], starts[1])
    }
}
