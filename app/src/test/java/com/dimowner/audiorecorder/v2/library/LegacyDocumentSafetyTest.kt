package com.dimowner.audiorecorder.v2.library

import com.dimowner.audiorecorder.BackgroundQueue
import com.dimowner.audiorecorder.data.FileRepository
import com.dimowner.audiorecorder.data.Prefs
import com.dimowner.audiorecorder.data.database.LocalRepositoryRoomImpl
import com.dimowner.audiorecorder.data.database.OnRecordsLostListener
import com.dimowner.audiorecorder.v2.data.room.RecordDao
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import io.mockk.*
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

class LegacyDocumentSafetyTest {
    private lateinit var dao: RecordDao
    private lateinit var files: FileRepository
    private lateinit var journal: LibraryDao
    private lateinit var repository: LocalRepositoryRoomImpl
    private fun record(id: Long, path: String) = RecordEntity(
        id, "Recording", 1000, 0, 0, 0, path, "m4a", 100,
        16000, 1, 128000, false, true, false, intArrayOf(1),
    )

    @Before fun setup() {
        LocalRepositoryRoomImpl.clearInstance()
        dao = mockk(relaxed = true)
        files = mockk(relaxed = true)
        journal = mockk(relaxed = true)
        every { journal.get(any()) } returns null
        repository = LocalRepositoryRoomImpl(dao, files, mockk<Prefs>(relaxed = true), journal)
    }
    @After fun cleanup() { LocalRepositoryRoomImpl.clearInstance() }

    @Test fun legacyReadDoesNotReportDocumentUriAsLostLocalFile() {
        every { dao.getRecordById(1) } returns record(1, "content://documents/audio")
        val listener = mockk<OnRecordsLostListener>(relaxed = true)
        repository.setOnRecordsLostListener(listener)
        assertNotNull(repository.getRecord(1))
        verify(exactly = 0) { listener.onLostRecords(any()) }
    }

    @Test fun legacyExpiryDoesNotDropExternalRowsWithoutDeletingTheirDocuments() {
        every { dao.getMovedToRecycleRecords() } returns listOf(
            record(1, "content://documents/audio").copy(isMovedToRecycle = true),
            record(2, "/private/expired.m4a").copy(isMovedToRecycle = true),
            record(3, "/private/held.m4a").copy(isMovedToRecycle = true),
        )
        every { journal.get(3) } returns LibraryEntry(3, "root", "folder", "", sourcePath = "/private/held.m4a")
        repository.removeOutdatedTrashRecords()
        verify(exactly = 0) { dao.deleteRecordById(1) }
        verify(exactly = 0) { files.deleteRecordFile("content://documents/audio") }
        verify(exactly = 0) { dao.deleteRecordById(3) }
        verify(exactly = 0) { files.deleteRecordFile("/private/held.m4a") }
        verify(exactly = 1) { dao.deleteRecordById(2) }
        verify(exactly = 1) { files.deleteRecordFile("/private/expired.m4a") }
    }
}
