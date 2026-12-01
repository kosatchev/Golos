package com.dimowner.audiorecorder.v2.app.records

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilter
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class RecordsFilteredMutationTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val observers = CoroutineScope(SupervisorJob() + dispatcher)
    private val player = mockk<PlayerContractNew.Player>(relaxed = true)
    private lateinit var db: AppDatabase
    private lateinit var source: RecordsDataSource
    private lateinit var library: LibraryRepository
    private lateinit var prefs: PrefsV2
    private lateinit var vm: RecordsViewModel

    private fun row(id: Long) = RecordEntity(id = id, name = "Meeting $id", duration = 1000,
        created = 1, added = 1, removed = Long.MAX_VALUE, path = "content://review/audio/$id.wav", format = "wav",
        size = 100, sampleRate = 8000, channelCount = 1, bitrate = 128000, isBookmarked = true,
        isWaveformProcessed = true, isMovedToRecycle = false, amps = intArrayOf(), description = "needle")

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("recording_library", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        db.recordDao().insertRecord(row(1))
        prefs = mockk(relaxed = true)
        var active = -1L
        every { prefs.recordedRecordId } returns -1
        every { prefs.activeRecordId } answers { active }
        every { prefs.activeRecordId = any() } answers { active = firstArg() }
        library = LibraryRepository(app, db, prefs)
        source = spyk(RecordsDataSourceImpl(prefs, db.recordDao(), mockk(relaxed = true), mockk(relaxed = true), library))
        vm = RecordsViewModel(source, prefs, player, mockk(relaxed = true), mockk(relaxed = true),
            dispatcher, dispatcher, app, library = library, savedStateHandle = SavedStateHandle())
        // Include the same library revision invalidation used by LibraryControls.
        observers.launch { library.snapshot.map { it.revision }.distinctUntilChanged().collect {
            vm.onAction(RecordsScreenAction.RefreshLibraryList)
        } }
        dispatcher.scheduler.runCurrent()
    }

    @After fun cleanup() {
        observers.cancel(); vm.viewModelScope.cancel(); db.close(); Dispatchers.resetMain(); unmockkAll()
    }

    private fun items() = vm.state.value.recordsMap.values.flatten()
    private fun search(text: String) {
        vm.onAction(RecordsScreenAction.UpdateSearchQuery(text)); dispatcher.scheduler.runCurrent()
    }
    private fun bookmarkedOnly() {
        vm.onAction(RecordsScreenAction.UpdateFilter(RecordsFilter(bookmarkedOnly = true)))
        dispatcher.scheduler.runCurrent()
    }
    private fun saveNote(text: String) {
        vm.onEditDescriptionRequest(items().single())
        vm.saveRecordDescription(1, text, false); dispatcher.scheduler.runCurrent()
    }

    @Test fun removingTheFlagImmediatelyRemovesTheRowFromTheBookmarkedList() {
        bookmarkedOnly()
        assertEquals(listOf(1L), items().map { it.recordId })
        vm.onAction(RecordsScreenAction.BookmarkRecord(1, false)); dispatcher.scheduler.runCurrent()
        assertFalse(requireNotNull(db.recordDao().getRecordById(1)).isBookmarked)
        assertTrue(items().isEmpty())
        assertTrue(vm.state.value.filter.bookmarkedOnly)
    }

    @Test fun aFilteredOutPlayerRemainsActiveAndCanBeAddedBackToBookmarks() {
        vm.onAction(RecordsScreenAction.PlayRecord(items().single()))
        bookmarkedOnly()
        clearMocks(player, answers = false)
        vm.onAction(RecordsScreenAction.BookmarkActiveRecord); dispatcher.scheduler.runCurrent()
        assertTrue(items().isEmpty())
        assertEquals(1L, vm.state.value.activeRecord?.recordId)
        assertEquals(1L, prefs.activeRecordId)
        assertFalse(requireNotNull(vm.state.value.activeRecord).isBookmarked)
        assertTrue(vm.state.value.showRecordPlaybackPanel)
        vm.onAction(RecordsScreenAction.BookmarkActiveRecord); dispatcher.scheduler.runCurrent()
        assertEquals(listOf(1L), items().map { it.recordId })
        assertTrue(items().single().isBookmarked)
        assertTrue(vm.state.value.showRecordPlaybackPanel)
        verify(exactly = 0) { player.stop() }
    }

    @Test fun changingTheOnlyMatchingNoteRemovesTheRowFromSearchResults() {
        search("needle")
        assertEquals(listOf(1L), items().map { it.recordId })
        saveNote("different text")
        assertEquals("different text", requireNotNull(db.recordDao().getRecordById(1)).description)
        assertTrue(items().isEmpty())
        assertEquals("needle", vm.state.value.searchQuery)
        assertFalse(vm.state.value.showEditDescriptionDialog)
    }

    @Test fun aNameMatchKeepsTheRowAfterItsNoteChanges() {
        search("Meeting")
        saveNote("different text")
        assertEquals(listOf(1L), items().map { it.recordId })
        assertEquals("different text", items().single().description)
    }

    @Test fun anUnfilteredMutationUpdatesFieldsWithoutReloadingTheList() {
        clearMocks(source, answers = false)
        vm.bookmarkRecord(1, false); dispatcher.scheduler.runCurrent()
        saveNote("different text")
        assertFalse(items().single().isBookmarked)
        assertEquals("different text", items().single().description)
        coVerify(exactly = 0) { source.getRecords(any<Int>(), any(), any(), any(), any()) }
    }

    @Test fun aRejectedFlagWriteKeepsTheCurrentResultWithoutReloading() {
        bookmarkedOnly()
        coEvery { source.setFlag(1, false) } returns false
        clearMocks(source, answers = false)
        vm.bookmarkRecord(1, false); dispatcher.scheduler.runCurrent()
        assertTrue(items().single().isBookmarked)
        assertTrue(requireNotNull(db.recordDao().getRecordById(1)).isBookmarked)
        coVerify(exactly = 0) { source.getRecords(any<Int>(), any(), any(), any(), any()) }
    }

    @Test fun aRejectedNoteSaveKeepsTheSearchResultAndDialogWithoutReloading() {
        search("needle")
        coEvery { source.updateRecordDescription(1, "different text", false) } returns false
        clearMocks(source, answers = false)
        saveNote("different text")
        assertEquals("needle", items().single().description)
        assertTrue(vm.state.value.showEditDescriptionDialog)
        coVerify(exactly = 0) { source.getRecords(any<Int>(), any(), any(), any(), any()) }
    }

    @Test fun aLateNoteSaveRefreshesTheCurrentSearchAndPreservesItsFilter() {
        db.recordDao().insertRecord(row(2).copy(name = "Second", description = "other"))
        search("needle")
        val finish = CompletableDeferred<Unit>()
        coEvery { source.updateRecordDescription(1, "different text", false) } coAnswers {
            finish.await(); library.saveDescription(1, "different text", false)
        }
        vm.onEditDescriptionRequest(items().single())
        vm.saveRecordDescription(1, "different text", false)
        vm.onEditDescriptionDismiss()
        bookmarkedOnly(); search("other")
        clearMocks(source, answers = false)
        finish.complete(Unit); dispatcher.scheduler.runCurrent()
        assertEquals("other", vm.state.value.searchQuery)
        assertTrue(vm.state.value.filter.bookmarkedOnly)
        assertEquals(listOf(2L), items().map { it.recordId })
        coVerify(exactly = 1) { source.getRecords(1, DEFAULT_PAGE_SIZE, any(), match { it.bookmarkedOnly }, "other") }
        coVerify(exactly = 0) { source.getRecords(any<Int>(), any(), any(), any(), "needle") }
    }
}
