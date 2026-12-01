package com.dimowner.audiorecorder.v2.data

import com.dimowner.audiorecorder.v2.data.model.Record
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordOperationsTest {
    @get:Rule val directory = TemporaryFolder()
    private val data = mockk<RecordsDataSource>(relaxed = true)
    private val prefs = mockk<PrefsV2>(relaxed = true)
    private fun record(id: Long) = Record(id, "take", 1000, 0, 0, Long.MAX_VALUE,
        java.io.File(directory.root, "take.wav").path, "wav", 10, 8000, 1, 128000,
        false, false, false, intArrayOf(), "")
    init { every { prefs.recordedRecordId } returns -1 }

    @Test fun localNameConflictIsReportedBeforeAnyMutation() = runTest {
        coEvery { data.getRecord(4) } returns record(4)
        directory.newFile("occupied.wav")
        val result = RecordOperations(data, prefs).rename(4, "occupied")
        assertEquals(RecordFailure.NAME_CONFLICT, (result as RecordResult.Failure).reason)
        coVerify(exactly = 0) { data.renameRecord(any(), any()) }
    }
    @Test fun aBatchReportsSuccessDeniedAndBusySeparately() = runTest {
        every { prefs.recordedRecordId } returns 3
        coEvery { data.moveRecordToRecycle(1) } returns true
        coEvery { data.moveRecordToRecycle(2) } throws SecurityException()
        val result = RecordOperations(data, prefs).recycleMany(listOf(1, 2, 3, 1))
        assertEquals(1, result.successCount)
        assertFalse(result.allSucceeded)
        assertEquals(RecordFailure.PERMISSION, (result.results.getValue(2) as RecordResult.Failure).reason)
        assertEquals(RecordFailure.BUSY, (result.results.getValue(3) as RecordResult.Failure).reason)
        coVerify(exactly = 1) { data.moveRecordToRecycle(1) }
        coVerify(exactly = 0) { data.moveRecordToRecycle(3) }
    }
    @Test fun cancellingABatchPreservesCompletedResultsAndIdentifiesUnfinishedIds() = runTest {
        coEvery { data.moveRecordToRecycle(1) } returns true
        coEvery { data.moveRecordToRecycle(2) } throws CancellationException("cancel")
        try {
            RecordOperations(data, prefs).recycleMany(listOf(1, 2, 3, 1))
            fail("Expected cancellation")
        } catch (cancel: BatchRecordCancelled) {
            assertTrue(cancel.completed.results.getValue(1).isSuccess)
            assertEquals(listOf(2L, 3L), cancel.unfinishedIds)
        }
        coVerify(exactly = 0) { data.moveRecordToRecycle(3) }
    }
    @Test fun cancellationIsNotConvertedToAUserFacingFailure() = runTest {
        coEvery { data.moveRecordToRecycle(1) } throws CancellationException("cancel")
        try {
            RecordOperations(data, prefs).recycle(1)
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
    }

    @Test fun emptyingTheTrashUsesTheSelectedRecycleVersionForEachEntry() = runTest {
        coEvery { data.getMovedToRecycleRecords() } returns listOf(
            record(1).copy(removed = 10, isMovedToRecycle = true),
            record(2).copy(removed = 20, isMovedToRecycle = true))
        coEvery { data.deleteRecycledRecord(1, 10) } returns true
        coEvery { data.deleteRecycledRecord(2, 20) } returns false
        val result = RecordOperations(data, prefs).deleteRecycled()
        assertEquals(1, result.successCount)
        assertFalse(result.allSucceeded)
        coVerify(exactly = 0) { data.deleteRecordAndFileForever(any()) }
    }
}
