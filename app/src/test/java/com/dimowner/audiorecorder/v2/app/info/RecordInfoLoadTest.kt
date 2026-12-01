package com.dimowner.audiorecorder.v2.app.info

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.*
import com.dimowner.audiorecorder.v2.data.model.Record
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
class RecordInfoLoadTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val records = mockk<RecordsDataSource>()
    private val operations = mockk<RecordOperations>()
    private val store = ViewModelStore()
    private lateinit var vm: RecordInfoViewModel
    private fun row(id: Long) = Record(id, "record$id", 1000, 1, 1, Long.MAX_VALUE,
        "/synthetic/info-$id.wav", "wav", 16044, 8000, 1, 0, false, true, false, intArrayOf(1), "note$id")
    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        coEvery { records.getRecord(any()) } answers { row(firstArg()) }
        vm = RecordInfoViewModel(dispatcher, records, mockk(relaxed = true), ApplicationProvider.getApplicationContext(), operations)
        store.put("info", vm)
    }
    @After fun close() { store.clear(); Dispatchers.resetMain(); unmockkAll() }

    @Test fun lateInitialReadCannotReplaceASuccessfullySavedDescription() = runTest(dispatcher) {
        val late = CompletableDeferred<Record?>()
        var count = 0
        coEvery { records.getRecord(1) } coAnswers { if (count++ == 0) row(1) else withContext(NonCancellable) { late.await() } }
        coEvery { operations.description(1, "new note", false) } returns RecordResult.Success(Unit)
        vm.load(1)
        assertNull(vm.description.value)
        vm.saveDescription(1, "new note", false)
        runCurrent()
        assertEquals("new note", vm.description.value)
        late.complete(row(1)); runCurrent()
        assertEquals("new note", vm.description.value)
        assertEquals("new note", vm.recordInfo.value!!.description)
    }
    @Test fun switchingRecordsRejectsOldMetadataEvenWhenTheReadIgnoresCancellation() = runTest(dispatcher) {
        val late = CompletableDeferred<Record?>()
        var count = 0
        coEvery { records.getRecord(1) } coAnswers { if (count++ == 0) row(1) else withContext(NonCancellable) { late.await() } }
        vm.load(1)
        vm.load(2); runCurrent()
        assertEquals("note2", vm.description.value)
        late.complete(row(1)); runCurrent()
        assertEquals(2L, vm.recordInfo.value!!.id)
        assertEquals("note2", vm.description.value)
    }
    @Test fun aDelayedSaveCannotPublishItsDescriptionOrCallbackToANewerRecord() = runTest(dispatcher) {
        val saved = CompletableDeferred<RecordResult<Unit>>()
        coEvery { operations.description(1, any(), false) } coAnswers { saved.await() }
        vm.load(1)
        var callback = false
        vm.saveDescription(1, "new note", false) { callback = true }
        vm.load(2)
        saved.complete(RecordResult.Success(Unit)); runCurrent()
        assertEquals(2L, vm.recordInfo.value!!.id)
        assertEquals("note2", vm.description.value)
        assertFalse(callback)
        assertFalse(vm.isSaving.value)
    }
    @Test fun aFailedInitialReadCanBeRetriedForTheSameId() = runTest(dispatcher) {
        coEvery { records.getRecord(1) } throws java.io.IOException("Synthetic read failure")
        vm.load(1); runCurrent()
        assertNull(vm.recordInfo.value)
        coEvery { records.getRecord(1) } returns row(1)
        vm.load(1); runCurrent()
        assertEquals(1L, vm.recordInfo.value!!.id)
        assertEquals("note1", vm.description.value)
    }
    @Test fun failedAndCancelledSavesReleaseBusyStateAndKeepTheCurrentNote() = runTest(dispatcher) {
        vm.load(1)
        coEvery { operations.description(1, any(), false) } throws CancellationException("Synthetic cancel")
        vm.saveDescription(1, "cancelled", false); runCurrent()
        assertFalse(vm.isSaving.value)
        assertEquals("note1", vm.description.value)
        coEvery { operations.description(1, any(), false) } returns RecordResult.Failure(RecordFailure.IO)
        var result = true
        vm.saveDescription(1, "failed", false) { result = it }; runCurrent()
        assertFalse(result)
        assertFalse(vm.isSaving.value)
        assertEquals("note1", vm.description.value)
    }
    @Test fun repeatedSubmitCannotStartASecondWrite() = runTest(dispatcher) {
        vm.load(1)
        val saved = CompletableDeferred<RecordResult<Unit>>()
        coEvery { operations.description(1, any(), false) } coAnswers { saved.await() }
        vm.saveDescription(1, "first", false)
        var rejected = false
        vm.saveDescription(1, "second", false) { rejected = !it }
        assertTrue(rejected)
        coVerify(exactly = 1) { operations.description(1, any(), false) }
        saved.complete(RecordResult.Success(Unit)); runCurrent()
        assertEquals("first", vm.description.value)
    }
}
