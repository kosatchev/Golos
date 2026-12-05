package com.dimowner.audiorecorder.v2.transcription

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dimowner.audiorecorder.v2.di.qualifiers.IoDispatcher
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.editing.AudioSegment
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject

data class BookmarksState(val recordId: Long = -1, val bookmarks: List<AudioBookmark> = emptyList(),
    val ready: Boolean = false, val busy: Boolean = false, val error: String = "",
    val captions: BookmarkCaptionIndex? = null, val automaticPlan: BookmarkBatch? = null, val notice: String = "")

interface BookmarksPresentation {
    val state: BookmarksState
    fun load(id: Long)
    fun add(at: Long)
    fun create(bookmark: AudioBookmark, done: () -> Unit)
    fun move(bookmark: AudioBookmark, at: Long, finished: () -> Unit)
    fun apply(batch: BookmarkBatch, done: () -> Unit)
    fun prepareAutomatic(ids: Set<String>, segments: List<AudioSegment>? = null)
    fun dismissAutomatic()
}

@HiltViewModel
class BookmarksViewModel @Inject constructor(application: Application, private val database: AppDatabase,
    private val library: LibraryRepository, @IoDispatcher private val io: CoroutineDispatcher) : AndroidViewModel(application), BookmarksPresentation {
    override var state by mutableStateOf(BookmarksState())
        private set
    private var observer: Job? = null
    private var generation = 0
    override fun load(id: Long) {
        observer?.cancel(); val revision = ++generation
        state = BookmarksState(recordId = id)
        if (id < 0) return
        observer = viewModelScope.launch {
            try {
                withContext(io) { library.reloadBookmarks(id) }
                // Marker updates must not wait for a large audio digest or word-index load.
                launch {
                    try {
                        database.bookmarkDao().observe(id).collect { rows ->
                            if (generation == revision) state = state.copy(bookmarks = rows.map { it.bookmark() }, ready = true)
                        }
                    } catch (cancel: CancellationException) { throw cancel
                    } catch (failure: Exception) { if (generation == revision) state = state.copy(error = message(failure)) }
                }
                launch {
                    try {
                        database.transcriptDao().observe(id).map { text ->
                            if (text?.state != Transcript.DONE) null
                            else listOf(text.alignmentJson, text.text, text.sourceHash, text.sidecarPath, text.alignmentRevision)
                        }.distinctUntilChanged().collectLatest { key ->
                            val captions = if (key == null) null else withContext(io) { library.readBookmarkCaptions(id) }
                            if (generation == revision) state = state.copy(captions = captions)
                        }
                    } catch (cancel: CancellationException) { throw cancel
                    } catch (failure: Exception) { if (generation == revision) state = state.copy(captions = null, error = message(failure)) }
                }

            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) { if (generation == revision) state = state.copy(error = message(failure)) }
        }
    }
    override fun add(at: Long) = change({ id -> Outcome.Applied(library.createBookmark(id,
        AudioBookmark(java.util.UUID.randomUUID().toString(), at), automatic = true)) })
    override fun create(bookmark: AudioBookmark, done: () -> Unit) = change({ id -> Outcome.Applied(library.createBookmark(id, bookmark)) }, done)
    override fun move(bookmark: AudioBookmark, at: Long, finished: () -> Unit) =
        moveBatch(BookmarkBatch(listOf(bookmark), times = mapOf(bookmark.id to at)), finished)
    fun moveBatch(batch: BookmarkBatch, finished: () -> Unit) =
        change({ id -> Outcome.Applied(library.applyBookmarkBatch(id, batch)) }, finished = finished)
    override fun apply(batch: BookmarkBatch, done: () -> Unit) = change({ id -> Outcome.Applied(library.applyBookmarkBatch(id, batch)) }, done)
    override fun prepareAutomatic(ids: Set<String>, segments: List<AudioSegment>?) = change({ id ->
        val plan = library.prepareBookmarkCaptions(id, ids, segments)
        when {
            plan == null -> Outcome.NoAlignment
            plan.overwriteCount > 0 -> Outcome.Preview(plan)
            else -> Outcome.Applied(library.applyBookmarkBatch(id, plan))
        }
    })
    override fun dismissAutomatic() { if (!state.busy) state = state.copy(automaticPlan = null) }
    fun reportAmbiguous() { state = state.copy(error = getApplication<Application>().getString(R.string.bookmarks_ambiguous)) }
    fun reportConflict() { state = state.copy(automaticPlan = null, error = getApplication<Application>().getString(R.string.bookmarks_changed)) }
    private sealed interface Outcome {
        data class Applied(val result: BookmarkWriteResult) : Outcome
        data class Preview(val batch: BookmarkBatch) : Outcome
        data object NoAlignment : Outcome
    }
    private fun change(action: suspend (Long) -> Outcome, done: () -> Unit = {}, finished: () -> Unit = {}) {
        if (state.busy || !state.ready) { finished(); return }
        val id = state.recordId; val revision = generation
        state = state.copy(busy = true, error = "", notice = "")
        viewModelScope.launch {
            try {
                val outcome = withContext(io) { action(id) }
                if (generation == revision) when (outcome) {
                    is Outcome.Preview -> state = state.copy(automaticPlan = outcome.batch)
                    Outcome.NoAlignment -> state = state.copy(error = getApplication<Application>().getString(R.string.bookmarks_need_alignment))
                    is Outcome.Applied -> {
                        val result = outcome.result
                        val text = getApplication<Application>().getString(R.string.bookmarks_result, result.changed, result.skipped) +
                            if (result.documentPending) " " + getApplication<Application>().getString(R.string.bookmarks_pending) else ""
                        state = state.copy(automaticPlan = null, notice = text)
                        done()
                    }
                }
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) { if (generation == revision) state = state.copy(automaticPlan = null, error = message(failure))
            } finally { if (generation == revision) state = state.copy(busy = false); finished() }
        }
    }
    private fun message(failure: Exception) = when (failure) {
        is BookmarkChangedException -> getApplication<Application>().getString(R.string.bookmarks_changed)
        is TranscriptFileConflict -> getApplication<Application>().getString(R.string.transcription_file_exists, failure.fileName)
        else -> getApplication<Application>().getString(R.string.bookmarks_failed)
    }
}
