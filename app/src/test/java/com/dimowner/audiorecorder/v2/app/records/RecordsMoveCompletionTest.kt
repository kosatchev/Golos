package com.dimowner.audiorecorder.v2.app.records

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.*
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.library.*
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class RecordsMoveCompletionTest {
    @Test fun oldMoveSuccessCallbackPreservesTheNewSelection() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val source = mockk<RecordsDataSource>(relaxed = true)
        val prefs = mockk<PrefsV2>(relaxed = true)
        every { prefs.recordedRecordId } returns -1
        every { prefs.activeRecordId } returns -1
        val rows = (1L..2L).map { id -> Record(id, "Record $id", 1000, 1, 1, Long.MAX_VALUE,
            "content://audit/$id.wav", "wav", 100, 8000, 1, 0, false, true, false, intArrayOf(), "") }
        coEvery { source.getRecords(any<Int>(), any(), any(), any(), any()) } returns rows
        coEvery { source.getRecords(any<List<Long>>()) } answers { val ids = firstArg<List<Long>>(); rows.filter { it.id in ids } }
        val vm = RecordsViewModel(source, prefs, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            dispatcher, dispatcher, app, savedStateHandle = SavedStateHandle())
        val library = mockk<LibraryRepository>(relaxed = true)
        val libraryVm = LibraryViewModel(app, library)
        val finish = CompletableDeferred<Unit>()
        coEvery { library.moveRecords(listOf(1L), "folder") } coAnswers { finish.await() }
        mockkObject(LibraryService.Companion)
        every { LibraryService.request(any()) } returns true
        try {
            vm.onStart(false); testScheduler.runCurrent()
            val one = vm.state.value.recordsMap.values.flatten().first { it.recordId == 1L }
            val two = vm.state.value.recordsMap.values.flatten().first { it.recordId == 2L }
            vm.onAction(RecordsScreenAction.MultiSelectAddItem(one))
            // Exact completion chain: LibraryMoveRecordsDialog -> RecordsScreen.onMoved.
            val requestGeneration = vm.state.value.selectionGeneration
            val onMoved = { vm.onAction(RecordsScreenAction.RecordsMoved(requestGeneration)) }
            libraryVm.move(listOf(1L), "folder") { success -> if (success) onMoved() }
            // The folder dialog closes immediately, before libraryVm.move finishes.
            vm.onAction(RecordsScreenAction.MultiSelectCancel)
            vm.onAction(RecordsScreenAction.MultiSelectAddItem(two))
            assertEquals(listOf(2L), vm.state.value.selection.ids)
            finish.complete(Unit)
            withContext(Dispatchers.Default) {
                withTimeout(10_000) { libraryVm.viewModelScope.coroutineContext[Job]!!.children.toList().joinAll() }
            }
            testScheduler.runCurrent()
            assertEquals(listOf(2L), vm.state.value.selection.ids)
            coVerify(exactly = 1) { library.moveRecords(listOf(1L), "folder") }
        } finally {
            libraryVm.viewModelScope.cancel(); vm.viewModelScope.cancel(); Dispatchers.resetMain(); unmockkAll()
        }
    }
}
