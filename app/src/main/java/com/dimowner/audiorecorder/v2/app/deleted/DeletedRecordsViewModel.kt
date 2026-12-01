/*
* Copyright 2024 Dmytro Ponomarenko
*
* Licensed under the Apache License, Version 2.0 (the "License");
* you may not use this file except in compliance with the License.
* You may obtain a copy of the License at
*
*     http://www.apache.org/licenses/LICENSE-2.0
*
* Unless required by applicable law or agreed to in writing, software
* distributed under the License is distributed on an "AS IS" BASIS,
* WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
* See the License for the specific language governing permissions and
* limitations under the License.
*/

package com.dimowner.audiorecorder.v2.app.deleted

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.app.Application
import android.content.Context
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dimowner.audiorecorder.util.TimeUtils
import com.dimowner.audiorecorder.v2.app.info.RecordInfoState
import com.dimowner.audiorecorder.v2.app.info.toRecordInfoState
import com.dimowner.audiorecorder.v2.app.records.DEFAULT_PAGE_SIZE
import com.dimowner.audiorecorder.v2.app.toInfoCombinedText
import com.dimowner.audiorecorder.v2.data.RecordsDataSource
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.di.qualifiers.IoDispatcher
import com.dimowner.audiorecorder.v2.di.qualifiers.MainDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
internal class DeletedRecordsViewModel @Inject constructor(
    private val recordsDataSource: RecordsDataSource,
    @param:MainDispatcher private val mainDispatcher: CoroutineDispatcher,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationContext context: Context,
    private val operations: com.dimowner.audiorecorder.v2.data.RecordOperations,
) : AndroidViewModel(context as Application) {

    private val _state = mutableStateOf(DeletedRecordsScreenState())
    val state: State<DeletedRecordsScreenState> = _state

    private val _event = MutableSharedFlow<DeletedRecordsScreenEvent?>()
    val event: SharedFlow<DeletedRecordsScreenEvent?> = _event

    private var currentPage = 0
    private var loadGeneration = 0L
    private var loadJob: Job? = null

    init {
        loadFirstPage()
    }

    private fun loadFirstPage() = loadPages(1, replace = true)

    private fun reloadLoadedPages() = loadPages(currentPage.coerceAtLeast(1), replace = true)

    private fun loadPages(lastPage: Int, replace: Boolean) {
        val generation = ++loadGeneration
        loadJob?.cancel()
        _state.value = _state.value.copy(isShowLoadingProgress = true)
        val firstPage = if (replace) 1 else currentPage + 1
        loadJob = viewModelScope.launch(mainDispatcher) {
            try {
                val (records, loadedPage, more) = withContext(ioDispatcher) {
                    val rows = mutableListOf<Record>()
                    var page = firstPage
                    var hasMore: Boolean
                    while (true) {
                        val batch = recordsDataSource.getMovedToRecycleRecords(page, DEFAULT_PAGE_SIZE)
                        rows += batch
                        hasMore = batch.size >= DEFAULT_PAGE_SIZE
                        if (!hasMore || page >= lastPage) break
                        page++
                    }
                    Triple(rows, page, hasMore)
                }
                if (generation != loadGeneration) return@launch
                currentPage = loadedPage
                val context: Context = getApplication<Application>().applicationContext
                _state.value = DeletedRecordsScreenState(
                    records = ((if (replace) emptyList() else _state.value.records) +
                        records.map { it.toDeletedRecordListItem(context) }).distinctBy { it.recordId },
                    hasMoreData = more,
                    isShowLoadingProgress = false,
                    revision = _state.value.revision + 1,
                )
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) {
                if (generation == loadGeneration) {
                    timber.log.Timber.w(failure, "Could not load recycle bin")
                    _state.value = _state.value.copy(isShowLoadingProgress = false)
                    emitEvent(DeletedRecordsScreenEvent.ErrorLoadEvent)
                }
            }
        }
    }

    fun loadNextPage() {
        if (!state.value.hasMoreData || state.value.isShowLoadingProgress) return
        loadPages(currentPage + 1, replace = false)
    }

    fun deleteAllRecordsFromRecycle() {
        viewModelScope.launch(ioDispatcher) {
            if (operations.deleteRecycled().allSucceeded) {
                withContext(mainDispatcher) {
                    loadFirstPage()
                }
            } else {
                withContext(mainDispatcher) {
                    emitEvent(DeletedRecordsScreenEvent.ErrorDeleteAllEvent)
                    loadFirstPage()
                }
            }
        }
    }

    fun showRecordInfo(recordId: Long) {
        viewModelScope.launch(ioDispatcher) {
            recordsDataSource.getRecord(recordId)?.toRecordInfoState()?.let {
                emitEvent(DeletedRecordsScreenEvent.RecordInformationEvent(it))
            }
        }
    }

    fun restoreRecord(recordId: Long) {
        viewModelScope.launch(ioDispatcher) {
            if (recordId != -1L && operations.restore(recordId).isSuccess) {
                withContext(mainDispatcher) {
                    reloadLoadedPages()
                    emitEvent(DeletedRecordsScreenEvent.RecordRestoredEvent)
                }
            } else {
                withContext(mainDispatcher) {
                    emitEvent(DeletedRecordsScreenEvent.ErrorRestoreEvent)
                }
            }
        }
    }

    fun deleteForeverRecord(recordId: Long) {
        viewModelScope.launch(ioDispatcher) {
            if (recordId != -1L && operations.delete(recordId).isSuccess) {
                withContext(mainDispatcher) {
                    reloadLoadedPages()
                    emitEvent(DeletedRecordsScreenEvent.RecordDeletedForeverEvent)
                }
            } else {
                withContext(mainDispatcher) {
                    emitEvent(DeletedRecordsScreenEvent.ErrorDeleteEvent)
                }
            }
        }
    }

    fun onAction(action: DeletedRecordsScreenAction) {
        when (action) {
            is DeletedRecordsScreenAction.ShowRecordInfo -> showRecordInfo(action.recordId)
            is DeletedRecordsScreenAction.RestoreRecord -> restoreRecord(action.recordId)
            is DeletedRecordsScreenAction.DeleteForeverRecord -> deleteForeverRecord(action.recordId)
            DeletedRecordsScreenAction.DeleteAllRecordsFromRecycle -> deleteAllRecordsFromRecycle()
            DeletedRecordsScreenAction.LoadNextPage -> loadNextPage()
        }
    }

    private fun emitEvent(event: DeletedRecordsScreenEvent) {
        viewModelScope.launch {
            _event.emit(event)
        }
    }
}

internal data class DeletedRecordsScreenState(
    val records: List<DeletedRecordListItem> = emptyList(),
    val hasMoreData: Boolean = false,
    val isShowLoadingProgress: Boolean = false,
    val revision: Long = 0,
)

internal data class DeletedRecordListItem(
    val recordId: Long,
    val name: String,
    val details: String,
    val duration: String,
    val isBookmarked: Boolean
)

internal sealed class DeletedRecordsScreenEvent {
    data class RecordInformationEvent(val recordInfo: RecordInfoState) : DeletedRecordsScreenEvent()
    data object RecordRestoredEvent : DeletedRecordsScreenEvent()
    data object RecordDeletedForeverEvent : DeletedRecordsScreenEvent()
    data object ErrorRestoreEvent : DeletedRecordsScreenEvent()
    data object ErrorDeleteEvent : DeletedRecordsScreenEvent()
    data object ErrorDeleteAllEvent : DeletedRecordsScreenEvent()
    data object ErrorLoadEvent : DeletedRecordsScreenEvent()
}

internal sealed class DeletedRecordsScreenAction {
    data class ShowRecordInfo(val recordId: Long) : DeletedRecordsScreenAction()
    data class RestoreRecord(val recordId: Long) : DeletedRecordsScreenAction()
    data class DeleteForeverRecord(val recordId: Long) : DeletedRecordsScreenAction()
    data object DeleteAllRecordsFromRecycle : DeletedRecordsScreenAction()
    data object LoadNextPage : DeletedRecordsScreenAction()
}

internal fun Record.toDeletedRecordListItem(context: Context): DeletedRecordListItem {
    return DeletedRecordListItem(
        recordId = this.id,
        name = this.name,
        details = this.toInfoCombinedText(context),
        duration =  TimeUtils.formatTimeIntervalHourMinSec2(this.durationMills),
        isBookmarked = this.isBookmarked
    )
}
