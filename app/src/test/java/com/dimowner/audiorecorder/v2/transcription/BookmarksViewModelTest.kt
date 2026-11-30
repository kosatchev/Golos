package com.dimowner.audiorecorder.v2.transcription

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class BookmarksViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val database = mockk<AppDatabase>()
    private val bookmarks = mockk<BookmarkDao>()
    private val transcripts = mockk<TranscriptDao>()
    private val library = mockk<LibraryRepository>()
    private val store = ViewModelStore()
    private val mark = AudioBookmark("chosen", 200, "manual")
    private val rows = MutableStateFlow(listOf(BookmarkRow(1, mark.id, mark.timeMs, mark.comment)))
    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        every { database.bookmarkDao() } returns bookmarks
        every { database.transcriptDao() } returns transcripts
        every { bookmarks.observe(any()) } returns rows
        every { transcripts.observe(any()) } returns MutableStateFlow(null)
        coEvery { library.reloadBookmarks(any()) } returns Unit
        coEvery { library.readBookmarkCaptions(any()) } returns null
    }
    @After fun close() { store.clear(); Dispatchers.resetMain() }
    private fun model() = BookmarksViewModel(ApplicationProvider.getApplicationContext(), database, library, dispatcher).also {
        store.put("bookmarks", it); it.load(1)
    }
    @Test fun automaticReplacementIsOnlyPreparedUntilExplicitlyApplied() = runTest(dispatcher) {
        val plan = BookmarkBatch(listOf(mark), comments = mapOf(mark.id to "automatic"), textRevision = "v")
        coEvery { library.prepareBookmarkCaptions(1, setOf(mark.id), null) } returns plan
        coEvery { library.applyBookmarkBatch(1, plan) } returns BookmarkWriteResult(1)
        val vm = model(); advanceUntilIdle()
        vm.prepareAutomatic(setOf(mark.id)); advanceUntilIdle()
        assertEquals(plan, vm.state.automaticPlan)
        coVerify(exactly = 0) { library.applyBookmarkBatch(any(), any()) }
        vm.apply(plan) {}; advanceUntilIdle()
        coVerify(exactly = 1) { library.applyBookmarkBatch(1, plan) }
        assertNull(vm.state.automaticPlan); assertFalse(vm.state.busy)
    }
    @Test fun aPendingDocumentIsReportedAsAppliedRatherThanAnUnchangedFailure() = runTest(dispatcher) {
        coEvery { library.applyBookmarkBatch(any(), any()) } returns BookmarkWriteResult(1, documentPending = true)
        val vm = model(); advanceUntilIdle(); var completed = false
        vm.apply(BookmarkBatch(listOf(mark), deleteIds = setOf(mark.id))) { completed = true }; advanceUntilIdle()
        assertTrue(completed); assertEquals("", vm.state.error)
        assertTrue(vm.state.notice.contains("sync") || vm.state.notice.contains("синхронизации"))
    }
    @Test fun moveFailureReleasesThePreviewAndReportsTheActualFailure() = runTest(dispatcher) {
        coEvery { library.applyBookmarkBatch(any(), any()) } throws java.io.IOException("provider unavailable")
        val vm = model(); advanceUntilIdle(); var finished = 0
        vm.move(mark, 500) { finished++ }; advanceUntilIdle()
        assertEquals(1, finished); assertFalse(vm.state.busy); assertTrue(vm.state.error.isNotEmpty())
    }
    @Test fun busyRejectionAndCancelledMovesAlwaysReleaseTheirPreview() = runTest(dispatcher) {
        val waiting = CompletableDeferred<BookmarkWriteResult>()
        coEvery { library.applyBookmarkBatch(any(), any()) } coAnswers { waiting.await() }
        val vm = model(); advanceUntilIdle(); var finished = 0
        vm.move(mark, 500) { finished++ }; runCurrent()
        assertTrue(vm.state.busy)
        vm.move(mark, 600) { finished++ }
        assertEquals(1, finished)
        coVerify(exactly = 1) { library.applyBookmarkBatch(any(), any()) }
        store.clear(); runCurrent()
        assertEquals(2, finished)
    }
    @Test fun anOldRecordCompletionNeverClosesOrChangesTheNewRecordState() = runTest(dispatcher) {
        val waiting = CompletableDeferred<BookmarkWriteResult>()
        coEvery { library.applyBookmarkBatch(any(), any()) } coAnswers { waiting.await() }
        val vm = model(); advanceUntilIdle(); var finished = 0
        vm.move(mark, 500) { finished++ }; runCurrent()
        vm.load(2); advanceUntilIdle()
        waiting.complete(BookmarkWriteResult(1)); advanceUntilIdle()
        assertEquals(2L, vm.state.recordId); assertEquals("", vm.state.notice); assertEquals("", vm.state.error)
        assertEquals(1, finished)
    }
    @Test fun missingAlignmentDoesNotRunAnEmptyOrInventedUpdate() = runTest(dispatcher) {
        coEvery { library.prepareBookmarkCaptions(1, setOf(mark.id), null) } returns null
        val vm = model(); advanceUntilIdle()
        vm.prepareAutomatic(setOf(mark.id)); advanceUntilIdle()
        assertTrue(vm.state.error.isNotEmpty()); assertNull(vm.state.automaticPlan)
        coVerify(exactly = 0) { library.applyBookmarkBatch(any(), any()) }
    }
    @Test fun markerUpdatesNeverWaitForTheTranscriptIndexToFinishLoading() = runTest(dispatcher) {
        val pending = CompletableDeferred<BookmarkCaptionIndex?>()
        every { transcripts.observe(any()) } returns MutableStateFlow(Transcript(1, state = Transcript.DONE, text = "word"))
        coEvery { library.readBookmarkCaptions(any()) } coAnswers { pending.await() }
        val vm = model(); runCurrent()
        assertTrue(vm.state.ready); assertNull(vm.state.captions)
        rows.value = listOf(BookmarkRow(1, mark.id, 900, "updated immediately")); runCurrent()
        assertEquals(900L, vm.state.bookmarks.single().timeMs)
        assertEquals("updated immediately", vm.state.bookmarks.single().comment)
        val index = BookmarkCaptionIndex(listOf(TranscriptWord("word", 0, 1000)))
        pending.complete(index); advanceUntilIdle()
        assertSame(index, vm.state.captions)
    }

}
