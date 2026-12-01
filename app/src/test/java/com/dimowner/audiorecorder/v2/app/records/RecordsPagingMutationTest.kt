package com.dimowner.audiorecorder.v2.app.records

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.*
import com.dimowner.audiorecorder.v2.data.room.*
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Real Room queries and library invalidation exercise mutation/pagination boundaries. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RecordsPagingMutationTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val observers = CoroutineScope(SupervisorJob() + dispatcher)
    private lateinit var db: AppDatabase
    private lateinit var source: RecordsDataSource
    private lateinit var vm: RecordsViewModel

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("recording_library", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        (1L..60L).forEach { id -> db.recordDao().insertRecord(RecordEntity(id = id, name = "Record $id",
            duration = 1000, created = 1000 - id, added = 1000 - id, removed = Long.MAX_VALUE,
            path = "content://audit/audio/$id.wav", format = "wav", size = 100,
            sampleRate = 8000, channelCount = 1, bitrate = 128000, isBookmarked = false,
            isWaveformProcessed = true, isMovedToRecycle = false, amps = intArrayOf(), description = "old note")) }
        val prefs = mockk<PrefsV2>(relaxed = true)
        every { prefs.recordedRecordId } returns -1
        every { prefs.activeRecordId } returns -1
        val library = LibraryRepository(app, db, prefs)
        source = RecordsDataSourceImpl(prefs, db.recordDao(), mockk(relaxed = true), mockk(relaxed = true), library)
        vm = RecordsViewModel(source, prefs, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            dispatcher, dispatcher, app, library = library, savedStateHandle = SavedStateHandle())
        // Same revision invalidation as the production LibraryControls composable.
        observers.launch { library.snapshot.map { it.revision }.distinctUntilChanged().collect {
            vm.onAction(RecordsScreenAction.RefreshLibraryList)
        } }
        vm.onStart(false); dispatcher.scheduler.runCurrent()
        assertEquals((1L..50L).toList(), items().map { it.recordId })
    }
    @After fun cleanup() {
        observers.cancel(); vm.viewModelScope.cancel(); db.close(); Dispatchers.resetMain(); unmockkAll()
    }
    private fun items() = vm.state.value.recordsMap.values.flatten()

    @Test fun singleRecycleThenPagingKeepsEveryRemainingRowAndTheRecycleButton() {
        vm.onAction(RecordsScreenAction.OnMoveToRecycleRecordRequest(items().first()))
        vm.onAction(RecordsScreenAction.MoveRecordToRecycle(1)); dispatcher.scheduler.runCurrent()
        assertTrue(requireNotNull(db.recordDao().getRecordById(1)).isMovedToRecycle)
        assertFalse(items().any { it.recordId == 1L })
        assertTrue(vm.state.value.showDeletedRecordsButton)
        assertEquals((2L..51L).toList(), items().map { it.recordId })
        vm.loadNextPage(); dispatcher.scheduler.runCurrent()
        val actual = items().map { it.recordId }
        assertEquals((2L..60L).toList(), actual)
        assertTrue(vm.state.value.showDeletedRecordsButton)
        assertEquals(1, vm.state.value.deletedRecordsCount)
        assertFalse(vm.state.value.hasMoreData)
        assertEquals((2L..60L).toList(), runBlocking { source.getAllRecords() }.map { it.id })
    }

    @Test fun pagingKeepsTheCommittedFlag() {
        vm.bookmarkRecord(1, true); dispatcher.scheduler.runCurrent()
        assertTrue(items().first { it.recordId == 1L }.isBookmarked)
        assertTrue(requireNotNull(db.recordDao().getRecordById(1)).isBookmarked)
        vm.loadNextPage(); dispatcher.scheduler.runCurrent()
        assertTrue(items().first { it.recordId == 1L }.isBookmarked)
        assertTrue(requireNotNull(db.recordDao().getRecordById(1)).isBookmarked)
    }

    @Test fun pagingKeepsTheCommittedNote() {
        vm.onEditDescriptionRequest(items().first())
        vm.saveRecordDescription(1, "updated note", false); dispatcher.scheduler.runCurrent()
        assertEquals("updated note", items().first { it.recordId == 1L }.description)
        vm.loadNextPage(); dispatcher.scheduler.runCurrent()
        assertEquals("updated note", items().first { it.recordId == 1L }.description)
        assertEquals("updated note", requireNotNull(db.recordDao().getRecordById(1)).description)
    }

}
