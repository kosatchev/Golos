package com.dimowner.audiorecorder.v2.transcription

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOn
import javax.inject.Inject

data class BookmarksState(val recordId: Long = -1, val bookmarks: List<AudioBookmark> = emptyList(),
    val ready: Boolean = false, val busy: Boolean = false, val error: String = "")

interface BookmarksPresentation {
    val state: BookmarksState
    fun load(id: Long)
    fun add(at: Long)
    fun save(bookmark: AudioBookmark, done: () -> Unit)
    fun delete(bookmark: AudioBookmark, done: () -> Unit)
}

@HiltViewModel
class BookmarksViewModel @Inject constructor(application: Application, private val database: AppDatabase,
    private val library: LibraryRepository) : AndroidViewModel(application), BookmarksPresentation {
    override var state by mutableStateOf(BookmarksState())
        private set
    private var observer: Job? = null
    override fun load(id: Long) {
        observer?.cancel()
        state = BookmarksState(recordId = id)
        if (id < 0) return
        observer = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { library.reloadBookmarks(id) }
                database.bookmarkDao().observe(id).flowOn(Dispatchers.IO).collect { rows ->
                    if (state.recordId == id) state = state.copy(bookmarks = rows.map { it.bookmark() }, ready = true)
                }
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) { if (state.recordId == id) state = state.copy(error = message(failure)) }
        }
    }
    override fun add(at: Long) = save(AudioBookmark(java.util.UUID.randomUUID().toString(), at)) { }
    override fun save(bookmark: AudioBookmark, done: () -> Unit) = change({ id -> library.saveBookmark(id, bookmark) }, done)
    override fun delete(bookmark: AudioBookmark, done: () -> Unit) = change({ id -> library.deleteBookmark(id, bookmark.id) }, done)
    private fun change(action: suspend (Long) -> Unit, done: () -> Unit) {
        if (state.busy || !state.ready) return
        val id = state.recordId
        state = state.copy(busy = true, error = "")
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { action(id) }
                if (state.recordId == id) done()
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) { if (state.recordId == id) state = state.copy(error = message(failure))
            } finally { if (state.recordId == id) state = state.copy(busy = false) }
        }
    }
    private fun message(failure: Exception) = if (failure is TranscriptFileConflict)
        getApplication<Application>().getString(R.string.transcription_file_exists, failure.fileName)
        else getApplication<Application>().getString(R.string.bookmarks_failed)
}
