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

package com.dimowner.audiorecorder.v2.app.records

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.app.Application
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.audio.AudioExportService
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.audio.player.PlayerState
import com.dimowner.audiorecorder.audio.player.PlayerContractNew.PlayerCallback
import com.dimowner.audiorecorder.exception.AppException
import com.dimowner.audiorecorder.util.AndroidUtils
import com.dimowner.audiorecorder.util.TimeUtils
import com.dimowner.audiorecorder.v2.app.info.RecordInfoState
import com.dimowner.audiorecorder.v2.app.info.toRecordInfoState
import com.dimowner.audiorecorder.v2.app.isDescriptionFileWriteSupported
import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilter
import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilterOptions
import com.dimowner.audiorecorder.v2.app.records.models.SortDropDownMenuItemId
import com.dimowner.audiorecorder.v2.app.toInfoCombinedText
import com.dimowner.audiorecorder.v2.audio.AudioRecorderDelegate
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.app.errorMessage
import com.dimowner.audiorecorder.v2.data.RecordsDataSource
import com.dimowner.audiorecorder.v2.analytics.AnalyticsTracker
import com.dimowner.audiorecorder.v2.data.extensions.checkForLostRecords
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.data.model.SortOrder
import com.dimowner.audiorecorder.v2.di.qualifiers.IoDispatcher
import com.dimowner.audiorecorder.v2.di.qualifiers.MainDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import java.io.File
import timber.log.Timber
import javax.inject.Inject

const val DEFAULT_PAGE_SIZE = 50

@HiltViewModel
internal class RecordsViewModel @Inject constructor(
    private val recordsDataSource: RecordsDataSource,
    private val prefs: PrefsV2,
    private val audioPlayer: PlayerContractNew.Player,
    private val audioRecorderDelegate: AudioRecorderDelegate,
    private val analyticsTracker: AnalyticsTracker,
    @param:MainDispatcher private val mainDispatcher: CoroutineDispatcher,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationContext context: Context,
    private val library: com.dimowner.audiorecorder.v2.library.LibraryRepository? = null,
    private val operations: com.dimowner.audiorecorder.v2.data.RecordOperations = com.dimowner.audiorecorder.v2.data.RecordOperations(recordsDataSource, prefs),
    private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(context as Application) {

    private val restoredQuery = RecordsQuery.fromBundle(savedStateHandle["records.query"])
    @Inject lateinit var sharing: com.dimowner.audiorecorder.v2.data.export.RecordSharing

    private val _state = mutableStateOf(RecordsScreenState(sortOrder = restoredQuery.sortOrder,
        filter = restoredQuery.filter, searchQuery = restoredQuery.search, searchInTranscripts = savedStateHandle.get<Boolean>("records.transcriptScope") ?: restoredQuery.searchInTranscripts,
        isSearchActive = savedStateHandle.get<Boolean>("records.searchOpen") ?: restoredQuery.search.isNotBlank()))
    val state: State<RecordsScreenState> = _state

    private val _event = MutableSharedFlow<RecordsScreenEvent?>()
    val event: SharedFlow<RecordsScreenEvent?> = _event

    private val playerCallback: PlayerCallback = object : PlayerCallback {
        override fun onStartPlay() {
            _state.value = _state.value.copy(
                showRecordPlaybackPanel = true,
            )
        }
        override fun onPlayProgress(mills: Long) {
            //Do nothing
        }
        override fun onPausePlay() {
            //Do nothing
        }
        override fun onSeek(mills: Long) {
            //Do nothing
        }
        override fun onStopPlay() {
            _state.value = _state.value.copy(
                showRecordPlaybackPanel = false,
            )
        }
        override fun onError(throwable: AppException) {
            //Do nothing
        }
    }

    private val queryLoader = RecordsQueryLoader(recordsDataSource, viewModelScope, ioDispatcher)
    private var listeningToPlayer = false
    private var selectionGeneration = 0L
    private var batchDialogGeneration = 0L
    private var operationGeneration = 0L
    private val descriptionSaves = mutableSetOf<Long>()

    private fun beginRecordOperation(record: RecordListItem) {
        operationGeneration++
        _state.value = _state.value.copy(operationSelectedRecord = record,
            showRenameDialog = false, showEditDescriptionDialog = false,
            showSaveAsDialog = false, showMoveToRecycleDialog = false,
            isSavingDescription = record.recordId in descriptionSaves)
    }

    private fun currentOperation(id: Long, generation: Long) =
        operationGeneration == generation && _state.value.operationSelectedRecord?.recordId == id

    init {
        (audioPlayer as? com.dimowner.audiorecorder.v2.audio.PlaybackController)?.let { controller ->
            viewModelScope.launch(mainDispatcher) {
                controller.snapshot.collectLatest { snapshot ->
                    val item = controller.queue.value.current
                    if (item != null && snapshot.path == item.path && _state.value.activeRecord?.recordId != item.id) {
                        val row = withContext(ioDispatcher) { recordsDataSource.getRecord(item.id) }
                        if (controller.snapshot.value.path == item.path && row != null) {
                            _state.value = _state.value.copy(activeRecord = row.toRecordListItem(getApplication()),
                                showRecordPlaybackPanel = snapshot.status != PlayerState.STOPPED)
                        }
                    }
                }
            }
        }
        viewModelScope.launch(ioDispatcher) {
            var revision = 0L
            var errorRevision = 0L
            queryLoader.state.collectLatest { loaded ->
                withContext(mainDispatcher) { showLoadingProgress(loaded.loading) }
                if (loaded.error != null && loaded.errorRevision != errorRevision) {
                    errorRevision = loaded.errorRevision
                    Timber.w(loaded.error, "Record list query failed")
                    emitEvent(RecordsScreenEvent.ShowErrorSnack(getApplication<Application>().getString(R.string.library_error)))
                }
                if (loaded.revision == 0L || loaded.revision == revision) return@collectLatest
                val context = getApplication<Application>().applicationContext
                val items = loaded.records.map { it.toRecordListItem(context) }
                val playerRecord = loaded.playerRecord?.toRecordListItem(context)
                val lost = if (loaded.resetPlayback) checkForLostRecords(loaded.records) else _state.value.lostRecords
                val (selectionRequest, selectedIds) = withContext(mainDispatcher) {
                    selectionGeneration to savedStateHandle.get<LongArray>("records.selection")?.toList().orEmpty()
                }
                val selected = if (selectedIds.isEmpty()) emptyList() else recordsDataSource.getRecords(selectedIds)
                    .filterNot { it.isMovedToRecycle }.map { it.toRecordListItem(context) }
                withContext(mainDispatcher) {
                    val latest = queryLoader.state.value
                    if (latest.requestId != loaded.requestId || latest.revision != loaded.revision) return@withContext
                    val activeId = prefs.activeRecordId
                    val active = if (loaded.resetPlayback) items.find { it.recordId == activeId }
                        ?: playerRecord?.takeIf { it.recordId == activeId }
                        ?: _state.value.activeRecord?.takeIf { it.recordId == activeId } else _state.value.activeRecord
                    val selectionIsCurrent = selectionGeneration == selectionRequest
                    _state.value = _state.value.copy(
                        recordsMap = items.groupRecordsByDate(context, loaded.query.sortOrder),
                        transcriptMatches = loaded.matches,
                        selection = if (selectionIsCurrent) RecordSelection(selected) else _state.value.selection,
                        filterOptions = loaded.options,
                        showDeletedRecordsButton = loaded.deletedCount > 0, deletedRecordsCount = loaded.deletedCount,
                        showRecordPlaybackPanel = if (loaded.resetPlayback) loaded.showPlayer && active != null else _state.value.showRecordPlaybackPanel,
                        activeRecord = active, hasMoreData = loaded.hasMore, isShowLoadingProgress = latest.loading,
                        isRecording = audioRecorderDelegate.provideAudioRecorder().isRecording,
                        recordedRecordId = prefs.recordedRecordId, lostRecords = lost,
                        showLostRecordsDialog = if (loaded.resetPlayback) lost.isNotEmpty() else _state.value.showLostRecordsDialog)
                    if (selectionIsCurrent) saveSelection()
                    revision = loaded.revision
                }
            }
        }
    }

    private fun currentQuery(): RecordsQuery {
        val state = _state.value
        val filter = if (library == null) state.filter else state.filter.copy(
            folderUri = library.selectedFolder.value, pendingOnly = library.pendingOnly.value)
        return RecordsQuery(state.sortOrder, filter, state.searchQuery, state.isSearchActive && state.searchInTranscripts)
    }

    private fun saveQuery() {
        savedStateHandle["records.query"] = currentQuery().toBundle()
        savedStateHandle["records.searchOpen"] = _state.value.isSearchActive
        savedStateHandle["records.transcriptScope"] = _state.value.searchInTranscripts
    }

    fun onStart(showPlayPanel: Boolean) {
        queryLoader.reload(currentQuery(), resetPlayback = true, showPlayer = showPlayPanel, activeId = prefs.activeRecordId)
        if (!listeningToPlayer) { audioPlayer.addPlayerCallback(playerCallback); listeningToPlayer = true }
    }

    fun onStop() {
        queryLoader.cancelPending()
        if (listeningToPlayer) { audioPlayer.removePlayerCallback(playerCallback); listeningToPlayer = false }
    }

    override fun onCleared() { onStop() }
    fun loadNextPage() = queryLoader.nextPage()

    /** Opens the search input in the top bar. The list is left untouched until text is typed. */
    private fun openSearch() {
        if (_state.value.isSearchActive) return
        multiSelectCancel()
        _state.value = _state.value.copy(
            isSearchActive = true,
            searchQuery = "",
            // The filter panel would overlay the search field, so it is closed on entry.
            showFilterPanel = false,
        )
        saveQuery()
        if (_state.value.searchInTranscripts) reloadFirstPage()
    }

    /** Closes the search input and reloads the unfiltered-by-text list. */
    private fun closeSearch() {
        if (!_state.value.isSearchActive) return
        val hadQuery = _state.value.searchQuery.isNotEmpty() || _state.value.searchInTranscripts
        _state.value = _state.value.copy(
            isSearchActive = false,
            searchQuery = "",
        )
        saveQuery()
        if (hadQuery) {
            reloadFirstPage()
        }
    }

    /**
     * Runs a new search for [query]. Called on every keystroke: the previous request is
     * cancelled so only the newest query can write its results into the state.
     */
    private fun updateSearchQuery(query: String) {
        if (_state.value.searchQuery == query) return
        _state.value = _state.value.copy(searchQuery = query, transcriptMatches = emptyMap())
        saveQuery()
        reloadFirstPage()
    }

    fun bookmarkRecord(recordId: Long, addToBookmarks: Boolean) {
        viewModelScope.launch(mainDispatcher) {
            try {
                if (!withContext(ioDispatcher) { recordsDataSource.setFlag(recordId, addToBookmarks) }) {
                    showInfoMessage(R.string.library_error)
                    return@launch
                }
                queryLoader.updateFlag(recordId, addToBookmarks)
                _state.value = _state.value.copy(
                    activeRecord = _state.value.activeRecord?.let {
                        if (it.recordId == recordId) it.copy(isBookmarked = addToBookmarks) else it
                    }).updateRecordInMap(recordId) { it.copy(isBookmarked = addToBookmarks) }
                if (currentQuery().filter.bookmarkedOnly) reloadFirstPage()
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (failure: Exception) {
                Timber.w(failure, "Could not update record flag")
                showInfoMessage(R.string.library_error)
            }
        }
    }

    fun onItemSelect(record: RecordListItem) {
        if (_state.value.selectedRecords.isNotEmpty()) {
            multiSelectAdd(record)
            return
        }
        _state.value = _state.value.copy(
            singleSelectedRecordId = if (_state.value.singleSelectedRecordId == record.recordId) null else record.recordId,
        )
    }

    private var folderPlaybackJob: kotlinx.coroutines.Job? = null
    private fun playFolder(folder: String) {
        if (_state.value.isRecording || _state.value.selectedRecords.isNotEmpty()) return
        val controller = audioPlayer as? com.dimowner.audiorecorder.v2.audio.PlaybackController ?: return
        folderPlaybackJob?.cancel()
        val query = currentQuery()
        val startRequest = controller.prepareStart()
        folderPlaybackJob = viewModelScope.launch(mainDispatcher) {
            try {
                val tracks = withContext(ioDispatcher) {
                    val result = mutableListOf<com.dimowner.audiorecorder.v2.audio.PlaybackQueueItem>()
                    val pageSize = if (query.searchInTranscripts && query.search.isNotBlank()) Int.MAX_VALUE else 200
                    var page = 1
                    do {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val batch = recordsDataSource.getRecords(page++, pageSize, query.sortOrder,
                            query.filter.copy(folderUri = folder), query.search, query.searchInTranscripts)
                        result += batch.filter { it.id != prefs.recordedRecordId && it.durationMills > 0 }.map {
                            com.dimowner.audiorecorder.v2.audio.PlaybackQueueItem(it.id, it.path, it.name, it.durationMills)
                        }
                    } while (batch.size == pageSize)
                    result
                }
                val first = tracks.firstOrNull() ?: return@launch
                if (prefs.recordedRecordId >= 0) return@launch
                controller.startIfCurrent(startRequest) {
                    if (audioPlayer.isPlaying()) audioPlayer.pause()
                    controller.installQueue(tracks)
                    prefs.activeRecordId = first.id
                    _state.value = _state.value.copy(showRecordPlaybackPanel = true)
                    controller.setPlaybackInterval(com.dimowner.audiorecorder.v2.audio.PlaybackInterval(first.path, first.duration))
                    val request = controller.prepareStart()
                    com.dimowner.audiorecorder.audio.player.AudioPlaybackService.startServiceForeground(
                        getApplication(), first.name, first.path, first.duration, request, positionMs = 0L)
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (failure: Exception) { Timber.w(failure); showInfoMessage(R.string.library_error) }
        }
    }

    private fun preparePlayback(record: RecordListItem) {
        folderPlaybackJob?.cancel()
        (audioPlayer as? com.dimowner.audiorecorder.v2.audio.PlaybackController)?.clearQueue()
        audioPlayer.stop()
        prefs.activeRecordId = record.recordId
        _state.value = _state.value.copy(
            activeRecord = record,
            showRecordPlaybackPanel = false,
        )
    }

    private fun playRecord(record: RecordListItem, timeMs: Long? = null) {
        if (_state.value.isRecording || record.recordId == _state.value.recordedRecordId ||
            _state.value.selectedRecords.isNotEmpty()) return
        preparePlayback(record)
        _state.value = _state.value.copy(showRecordPlaybackPanel = true)
        emitEvent(RecordsScreenEvent.StartPlayback(record.recordId, timeMs))
    }

    private fun stopRecordPlayback() {
        folderPlaybackJob?.cancel()
        audioPlayer.stop()
        _state.value = _state.value.copy(showRecordPlaybackPanel = false)
        emitEvent(RecordsScreenEvent.StopPlayback())
    }

    private fun bookmarkActiveRecord() {
        val record = _state.value.activeRecord ?: return
        bookmarkRecord(record.recordId, !record.isBookmarked)
    }

    private fun playNextRecord() {
        if ((audioPlayer as? com.dimowner.audiorecorder.v2.audio.PlaybackController)?.queue?.value?.items?.isNotEmpty() == true) {
            com.dimowner.audiorecorder.audio.player.AudioPlaybackService.stepQueue(getApplication(), 1); return
        }
        val allRecords = _state.value.recordsMap.values.flatten()
        val activeRecord = _state.value.activeRecord ?: return
        val currentIndex = allRecords.indexOfFirst { it.recordId == activeRecord.recordId }
        val nextRecord = allRecords.getOrNull(currentIndex + 1) ?: return
        // Capture panel visibility before stop() synchronously triggers onStopPlay()
        // which would set showRecordPlaybackPanel = false, causing an animation glitch.
        val wasShowingPanel = _state.value.showRecordPlaybackPanel
        audioPlayer.stop()
        prefs.activeRecordId = nextRecord.recordId
        _state.value = _state.value.copy(
            activeRecord = nextRecord,
            showRecordPlaybackPanel = wasShowingPanel,
        )
    }

    private fun playPreviousRecord() {
        if ((audioPlayer as? com.dimowner.audiorecorder.v2.audio.PlaybackController)?.queue?.value?.items?.isNotEmpty() == true) {
            com.dimowner.audiorecorder.audio.player.AudioPlaybackService.stepQueue(getApplication(), -1); return
        }
        val allRecords = _state.value.recordsMap.values.flatten()
        val activeRecord = _state.value.activeRecord ?: return
        val currentIndex = allRecords.indexOfFirst { it.recordId == activeRecord.recordId }
        if (currentIndex <= 0) return
        val previousRecord = allRecords.getOrNull(currentIndex - 1) ?: return
        // Capture panel visibility before stop() synchronously triggers onStopPlay()
        // which would set showRecordPlaybackPanel = false, causing an animation glitch.
        val wasShowingPanel = _state.value.showRecordPlaybackPanel
        audioPlayer.stop()
        prefs.activeRecordId = previousRecord.recordId
        _state.value = _state.value.copy(
            activeRecord = previousRecord,
            showRecordPlaybackPanel = wasShowingPanel,
        )
    }

    fun updateListWithSortOrder(sortOrderId: SortDropDownMenuItemId) {
        _state.value = _state.value.copy(sortOrder = sortOrderId.toSortOrder())
        saveQuery()
        reloadFirstPage()
    }

    private fun toggleFilterPanel() {
        _state.value = _state.value.copy(showFilterPanel = !_state.value.showFilterPanel)
    }

    private fun updateFilter(filter: RecordsFilter) {
        _state.value = _state.value.copy(filter = filter)
        saveQuery()
        reloadFirstPage()
    }

    private fun clearFilter() {
        if (_state.value.filter.isEmpty) return
        _state.value = _state.value.copy(filter = RecordsFilter())
        saveQuery()
        reloadFirstPage()
    }

    /**
     * Reloads the first page of records honoring the currently active sort order, filter
     * (including bookmarked-only) and search query. Used whenever one of those changes.
     */
    private fun reloadFirstPage() { queryLoader.reload(currentQuery()) }

    fun shareRecord(recordId: Long) {
        multiSelectCancel()
        viewModelScope.launch(ioDispatcher) {
            val result = sharing.share(listOf(recordId))
            if (!result.isSuccess) emitEvent(RecordsScreenEvent.ShowErrorSnack(result.errorMessage(getApplication())))
        }
    }

    fun showRecordInfo(recordId: Long) {
        multiSelectCancel()
        viewModelScope.launch(ioDispatcher) {
            recordsDataSource.getRecord(recordId)?.toRecordInfoState()?.let {
                emitEvent(RecordsScreenEvent.RecordInformationEvent(it))
            }
        }
    }

    fun onRenameRecordRequest(record: RecordListItem) {
        multiSelectCancel()
        beginRecordOperation(record)
        _state.value = _state.value.copy(
            showRenameDialog = true,
            operationSelectedRecord = record
        )
    }

    fun onRenameRecordDismiss() {
        operationGeneration++
        _state.value = _state.value.copy(
            showRenameDialog = false,
        )
    }

    fun renameRecord(recordId: Long, newName: String) {
        val generation = operationGeneration
        viewModelScope.launch(mainDispatcher) {
            try {
                val result = withContext(ioDispatcher) { operations.rename(recordId, newName) }
                if (result.isSuccess) {
                    showInfoMessage(R.string.msg_record_renamed, newName)
                    _state.value = _state.value.copy(
                        recordsMap = _state.value.recordsMap.mapRecordInMap(recordId) { it.copy(name = newName) },
                        activeRecord = _state.value.activeRecord?.let { if (it.recordId == recordId) it.copy(name = newName) else it })
                    if (currentOperation(recordId, generation)) _state.value = _state.value.copy(showRenameDialog = false, operationSelectedRecord = null)
                } else emitEvent(RecordsScreenEvent.ShowErrorSnack(result.errorMessage(getApplication<Application>())))
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (failure: Exception) {
                Timber.w(failure, "Could not rename recording")
                showInfoMessage(R.string.library_error)
            }
        }
    }

    fun onEditDescriptionRequest(record: RecordListItem) {
        multiSelectCancel()
        beginRecordOperation(record)
        _state.value = _state.value.copy(
            showEditDescriptionDialog = true,
            saveDescriptionToFile = prefs.saveDescriptionToFile,
            operationSelectedRecord = record
        )
    }

    fun onEditDescriptionDismiss() {
        operationGeneration++
        _state.value = _state.value.copy(
            showEditDescriptionDialog = false,
            operationSelectedRecord = null,
            isSavingDescription = false,
        )
    }

    fun saveRecordDescription(recordId: Long, description: String, writeToFile: Boolean) {
        if (recordId < 0 || !descriptionSaves.add(recordId)) return
        val generation = operationGeneration
        val isFileWriteSupported = _state.value.operationSelectedRecord
            ?.takeIf { it.recordId == recordId }?.let { isDescriptionFileWriteSupported(it.format, it.path) } ?: true
        if (isFileWriteSupported) prefs.saveDescriptionToFile = writeToFile
        if (_state.value.operationSelectedRecord?.recordId == recordId)
            _state.value = _state.value.copy(isSavingDescription = true)
        viewModelScope.launch(mainDispatcher) {
            try {
                val result = withContext(ioDispatcher) { operations.description(recordId, description, writeToFile) }
                if (result.isSuccess) {
                    val saved = description.take(com.dimowner.audiorecorder.AppConstantsV2.RECORD_DESCRIPTION_MAX_LENGTH)
                    queryLoader.updateDescription(recordId, saved)
                    _state.value = _state.value.copy(
                        recordsMap = _state.value.recordsMap.mapRecordInMap(recordId) { it.copy(description = saved) },
                        activeRecord = _state.value.activeRecord?.let { if (it.recordId == recordId) it.copy(description = saved) else it })
                    if (currentOperation(recordId, generation)) _state.value = _state.value.copy(
                        showEditDescriptionDialog = false, operationSelectedRecord = null, isSavingDescription = false)
                    if (currentQuery().search.isNotBlank()) reloadFirstPage()
                } else emitEvent(RecordsScreenEvent.ShowErrorSnack(result.errorMessage(getApplication())))
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (failure: Exception) {
                Timber.w(failure, "Could not save record description")
                showInfoMessage(R.string.library_error)
            } finally {
                descriptionSaves.remove(recordId)
                if (_state.value.operationSelectedRecord?.recordId == recordId)
                    _state.value = _state.value.copy(isSavingDescription = false)
            }
        }
    }

    fun openRecordWithAnotherApp(recordId: Long) {
        multiSelectCancel()
        audioPlayer.stop()
        viewModelScope.launch(ioDispatcher) {
            val result = sharing.open(recordId)
            if (!result.isSuccess) emitEvent(RecordsScreenEvent.ShowErrorSnack(result.errorMessage(getApplication())))
        }
    }

    fun onSaveAsRequest(record: RecordListItem) {
        multiSelectCancel()
        beginRecordOperation(record)
        _state.value = _state.value.copy(
            showSaveAsDialog = true,
            operationSelectedRecord = record
        )
    }

    fun onSaveAsDismiss() {
        operationGeneration++
        _state.value = _state.value.copy(
            showSaveAsDialog = false,
        )
    }

    fun saveRecordAs(recordId: Long) {
        multiSelectCancel()
        val generation = operationGeneration
        viewModelScope.launch(mainDispatcher) {
            try {
                AudioExportService.request(getApplication<Application>(), recordId)
                if (currentOperation(recordId, generation)) _state.value = _state.value.copy(
                    showSaveAsDialog = false, operationSelectedRecord = null)
            } catch (failure: RuntimeException) {
                Timber.w(failure, "Could not start record export")
                showInfoMessage(R.string.library_error)
            }
        }
    }

    fun onMoveToRecycleRecordRequest(record: RecordListItem) {
        multiSelectCancel()
        beginRecordOperation(record)
        _state.value = _state.value.copy(
            showMoveToRecycleDialog = true,
            operationSelectedRecord = record
        )
    }

    fun onMoveToRecycleRecordDismiss() {
        operationGeneration++
        _state.value = _state.value.copy(
            showMoveToRecycleDialog = false,
        )
    }

    /** Called on main after a confirmed mutation, using the player target at that moment. */
    private fun applyRecycledRecords(ids: Set<Long>, refresh: Boolean = true) {
        if (prefs.activeRecordId in ids) {
            // Includes paused and preparing playback, whose isPlaying() is false.
            audioPlayer.stop()
            prefs.activeRecordId = -1
            _state.value = _state.value.copy(showRecordPlaybackPanel = false)
        }
        val remaining = _state.value.selectedRecords.filterNot { it.recordId in ids }
        _state.value = _state.value.copy(
            recordsMap = _state.value.recordsMap.mapValues { (_, rows) -> rows.filterNot { it.recordId in ids } }
                .filterValues { it.isNotEmpty() },
            activeRecord = _state.value.activeRecord?.takeUnless { it.recordId in ids },
            selection = RecordSelection(remaining),
        )
        saveSelection()
        queryLoader.recordsRemoved(ids)
        if (refresh && ids.isNotEmpty()) reloadFirstPage()
    }

    private fun moveRecordToRecycle(recordId: Long) {
        val generation = operationGeneration
        showLoadingProgress(true)
        viewModelScope.launch(mainDispatcher) {
            var confirmed = false
            try {
                val record = withContext(ioDispatcher) { recordsDataSource.getRecord(recordId) }
                if (record != null && withContext(ioDispatcher) {
                    operations.recycle(recordId).also { confirmed = it.isSuccess }
                }.isSuccess) {
                    applyRecycledRecords(setOf(recordId))
                    _state.value = _state.value.copy(showDeletedRecordsButton = true)
                    if (currentOperation(recordId, generation)) _state.value = _state.value.copy(
                        showMoveToRecycleDialog = false, operationSelectedRecord = null)
                    emitEvent(RecordsScreenEvent.RecordMovedToRecycleSnack(recordId, record.name))
                } else showInfoMessage(R.string.msg_move_to_trash_failed)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                if (confirmed) applyRecycledRecords(setOf(recordId), refresh = false)
                throw cancel
            } catch (failure: Exception) {
                Timber.w(failure, "Could not recycle recording")
                showInfoMessage(R.string.msg_move_to_trash_failed)
            } finally { showLoadingProgress(queryLoader.state.value.loading) }
        }
    }

    fun handleRestoreRecordFromRecycle(recordId: Long) {
        showLoadingProgress(true)
        viewModelScope.launch(mainDispatcher) {
            try {
                if (withContext(ioDispatcher) { operations.restore(recordId) }.isSuccess) {
                    if (prefs.activeRecordId < 0) prefs.activeRecordId = recordId
                    // Reload through the current query so undo also respects filters and paging.
                    reloadFirstPage()
                    val record = withContext(ioDispatcher) { recordsDataSource.getRecord(recordId) }
                    showInfoMessage(R.string.msg_recording_restored, record?.name ?: "")
                } else showInfoMessage(R.string.msg_operation_failed_generic)
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (failure: Exception) {
                Timber.w(failure, "Could not restore recording")
                showInfoMessage(R.string.msg_operation_failed_generic)
            } finally { showLoadingProgress(queryLoader.state.value.loading) }
        }
    }

    private fun showLoadingProgress(value: Boolean) {
        _state.value = _state.value.copy(isShowLoadingProgress = value)
    }

    private fun showInfoMessage(@StringRes resId: Int) {
        val context: Context = getApplication<Application>().applicationContext
        emitEvent(
            RecordsScreenEvent.ShowInfoSnack(
                context.getString(resId)
            )
        )
    }

    private fun showInfoMessage(@StringRes resId: Int, vararg formatArgs: Any) {
        val context: Context = getApplication<Application>().applicationContext
        emitEvent(
            RecordsScreenEvent.ShowInfoSnack(
                context.getString(resId, *formatArgs)
            )
        )
    }

    @SuppressWarnings("CyclomaticComplexMethod")
    fun onAction(action: RecordsScreenAction) {
        when (action) {
            RecordsScreenAction.RefreshLibraryList -> reloadFirstPage()
            is RecordsScreenAction.OnStartRecordsScreen -> onStart(action.showPlayPanel)
            is RecordsScreenAction.OnStopRecordsScreen -> onStop()
            is RecordsScreenAction.UpdateListWithSortOrder -> updateListWithSortOrder(action.sortOrderId)
            is RecordsScreenAction.PlayFolder -> playFolder(action.folderUri)
            is RecordsScreenAction.SearchTranscripts -> {
                _state.value = _state.value.copy(searchInTranscripts = action.enabled, transcriptMatches = emptyMap())
                saveQuery(); reloadFirstPage()
            }
            RecordsScreenAction.OpenSearch -> openSearch()
            RecordsScreenAction.CloseSearch -> closeSearch()
            is RecordsScreenAction.UpdateSearchQuery -> updateSearchQuery(action.query)
            RecordsScreenAction.ToggleFilterPanel -> toggleFilterPanel()
            is RecordsScreenAction.UpdateFilter -> updateFilter(action.filter)
            RecordsScreenAction.ClearFilter -> clearFilter()
            is RecordsScreenAction.BookmarkRecord -> bookmarkRecord(action.recordId, action.addToBookmarks)
            RecordsScreenAction.BookmarkActiveRecord -> bookmarkActiveRecord()
            RecordsScreenAction.PlayNextRecord -> playNextRecord()
            RecordsScreenAction.PlayPreviousRecord -> playPreviousRecord()
            is RecordsScreenAction.OnItemSelect -> onItemSelect(action.record)
            is RecordsScreenAction.PlaySearchMatch -> playRecord(action.record, action.timeMs)
            is RecordsScreenAction.PlayRecord -> playRecord(action.record)
            RecordsScreenAction.StopRecordPlayback -> stopRecordPlayback()
            is RecordsScreenAction.ShareRecord -> shareRecord(action.recordId)
            is RecordsScreenAction.ShowRecordInfo -> showRecordInfo(action.recordId)
            is RecordsScreenAction.OnRenameRecordRequest -> onRenameRecordRequest(action.record)
            is RecordsScreenAction.OpenRecordWithAnotherApp -> openRecordWithAnotherApp(action.recordId)
            is RecordsScreenAction.OnSaveAsRequest -> onSaveAsRequest(action.record)
            is RecordsScreenAction.OnMoveToRecycleRecordRequest -> onMoveToRecycleRecordRequest(action.record)
            is RecordsScreenAction.MoveRecordToRecycle -> moveRecordToRecycle(action.recordId)
            RecordsScreenAction.OnMoveToRecycleRecordDismiss -> onMoveToRecycleRecordDismiss()
            is RecordsScreenAction.RestoreRecordFromRecycle -> handleRestoreRecordFromRecycle(action.recordId)
            is RecordsScreenAction.SaveRecordAs -> saveRecordAs(action.recordId)
            RecordsScreenAction.OnSaveAsDismiss -> onSaveAsDismiss()
            is RecordsScreenAction.RenameRecord -> renameRecord(action.recordId, action.newName)
            RecordsScreenAction.OnRenameRecordDismiss -> onRenameRecordDismiss()
            is RecordsScreenAction.OnEditDescriptionRequest -> onEditDescriptionRequest(action.record)
            is RecordsScreenAction.SaveRecordDescription -> saveRecordDescription(action.recordId, action.description, action.writeToFile)
            RecordsScreenAction.OnEditDescriptionDismiss -> onEditDescriptionDismiss()
            is RecordsScreenAction.MultiSelectAddItem -> multiSelectAdd(action.selectedRecord)
            RecordsScreenAction.MultiSelectCancel -> multiSelectCancel()
            is RecordsScreenAction.RecordsMoved -> {
                if (action.selectionGeneration == selectionGeneration) multiSelectCancel()
            }
            is RecordsScreenAction.MultiSelectMoveToRecycle -> multiSelectMoveToRecycle()
            is RecordsScreenAction.MultiSelectMoveToRecycleRequest ->
                multiSelectMoveToRecycleRequest()
            RecordsScreenAction.MultiSelectMoveToRecycleDismiss -> multiSelectMoveToRecycleDismiss()
            is RecordsScreenAction.MultiSelectSaveAs -> multiSelectSaveAs()
            is RecordsScreenAction.MultiSelectSaveAsRequest -> multiSelectSaveAsRequest()
            RecordsScreenAction.MultiSelectSaveAsDismiss -> multiSelectSaveAsDismiss()
            is RecordsScreenAction.MultiSelectShare -> multiSelectShare(action.selectedRecords)
            RecordsScreenAction.DismissLostRecordsDialog -> dismissLostRecordsDialog()
            RecordsScreenAction.LoadNextPage -> loadNextPage()
        }
    }

    private fun multiSelectAdd(selected: RecordListItem) {
        _state.value = _state.value.copy(selection = _state.value.selection.toggle(selected), singleSelectedRecordId = null)
        saveSelection()
    }

    private fun multiSelectCancel() {
        _state.value = _state.value.copy(selection = RecordSelection(), singleSelectedRecordId = null)
        saveSelection()
    }

    /** Membership changes invalidate earlier reads; metadata-only refreshes retain ownership. */
    private fun saveSelection() {
        val ids = _state.value.selection.ids.toLongArray()
        if (ids.toSet() != savedStateHandle.get<LongArray>("records.selection")?.toSet().orEmpty())
            selectionGeneration++
        savedStateHandle["records.selection"] = ids
        _state.value = _state.value.copy(selectionGeneration = selectionGeneration)
    }

    private fun currentBatch(selection: Long, dialog: Long) =
        selectionGeneration == selection && batchDialogGeneration == dialog

    private fun multiSelectShare(selectedRecords: List<RecordListItem>) {
        val ids = selectedRecords.map { it.recordId }
        val selection = selectionGeneration
        val dialog = batchDialogGeneration
        viewModelScope.launch(ioDispatcher) {
            val result = sharing.share(ids)
            if (result.isSuccess) withContext(mainDispatcher) {
                if (currentBatch(selection, dialog)) multiSelectCancel()
            }
            else emitEvent(RecordsScreenEvent.ShowErrorSnack(result.errorMessage(getApplication())))
        }
    }

    private fun multiSelectSaveAsRequest() {
        batchDialogGeneration++
        _state.value = _state.value.copy(
            showSaveAsMultipleDialog = true, showMoveToRecycleMultipleDialog = false,
        )
    }

    private fun multiSelectSaveAs() {
        val ids = state.value.selection.ids
        val selection = selectionGeneration
        val dialog = batchDialogGeneration
        viewModelScope.launch(mainDispatcher) {
            try {
                val recordList = withContext(ioDispatcher) { recordsDataSource.getRecords(ids) }
                if (recordList.isNotEmpty()) {
                    //Download record file with Service
                    AudioExportService.request(
                        getApplication<Application>().applicationContext,
                        recordList
                            .map { it.id }
                            .toCollection(ArrayList())
                    )
                    if (currentBatch(selection, dialog)) {
                        multiSelectCancel()
                        _state.value = _state.value.copy(showSaveAsMultipleDialog = false)
                    }
                } else {
                    showInfoMessage(R.string.error_unknown)
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (failure: Exception) {
                Timber.w(failure, "Could not start batch export")
                showInfoMessage(R.string.library_error)
            }
        }
    }

    private fun multiSelectMoveToRecycleRequest() {
        batchDialogGeneration++
        _state.value = _state.value.copy(
            showMoveToRecycleMultipleDialog = true, showSaveAsMultipleDialog = false,
        )
    }

    private fun multiSelectMoveToRecycleDismiss() {
        batchDialogGeneration++
        _state.value = _state.value.copy(
            showMoveToRecycleMultipleDialog = false,
        )
    }

    private fun multiSelectSaveAsDismiss() {
        batchDialogGeneration++
        _state.value = _state.value.copy(
            showSaveAsMultipleDialog = false,
        )
    }

    private fun multiSelectMoveToRecycle() {
        val selected = state.value.selectedRecords
        val dialog = batchDialogGeneration
        showLoadingProgress(true)
        viewModelScope.launch(mainDispatcher) {
            var confirmed: com.dimowner.audiorecorder.v2.data.BatchRecordResult? = null
            try {
                val result = withContext(ioDispatcher) {
                    operations.recycleMany(selected.map { it.recordId }).also { confirmed = it }
                }
                if (result.successCount > 0) {
                    applyRecycledRecords(result.results.filterValues { it.isSuccess }.keys)
                    if (batchDialogGeneration == dialog)
                        _state.value = _state.value.copy(showMoveToRecycleMultipleDialog = false)
                    multipleMoveToRecycleSuccessSnack(selected, result.successCount)
                } else multipleMoveToRecycleFailSnack()
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                // A cancelled batch can already have committed some rows. Reconcile those IDs
                // even when navigation cancelled the ViewModel's job, then propagate cancellation.
                val completed = (cancel as? com.dimowner.audiorecorder.v2.data.BatchRecordCancelled)?.completed ?: confirmed
                val removed = completed?.results?.filterValues { it.isSuccess }?.keys.orEmpty()
                applyRecycledRecords(removed, refresh = false)
                throw cancel
            } finally { showLoadingProgress(queryLoader.state.value.loading) }
        }
    }

    private fun multipleMoveToRecycleSuccessSnack(selectedRecords: List<RecordListItem>, deletedRecordsCount: Int) {
        if (selectedRecords.size == 1) {
            val record = selectedRecords.first()
            emitEvent(
                RecordsScreenEvent.RecordMovedToRecycleSnack(
                    record.recordId,
                    record.name
                )
            )
        } else {
            emitEvent(
                RecordsScreenEvent.FewRecordsMovedToRecycleSnack(
                    deletedRecordsCount,
                    selectedRecords.size
                )
            )
        }
    }

    private fun multipleMoveToRecycleFailSnack() {
        val context: Context = getApplication<Application>().applicationContext
        if (state.value.selectedRecords.size > 1) {
            emitEvent(
                RecordsScreenEvent.ShowErrorSnack(
                    context.getString(R.string.msg_multiple_move_to_trash_failed)
                )
            )
        } else {
            emitEvent(
                RecordsScreenEvent.ShowErrorSnack(
                    context.getString(R.string.msg_move_to_trash_failed)
                )
            )
        }
    }

    private fun emitEvent(event: RecordsScreenEvent) {
        viewModelScope.launch {
            _event.emit(event)
        }
    }

    fun dismissLostRecordsDialog() {
        _state.value = _state.value.copy(
            showLostRecordsDialog = false,
            lostRecords = emptyList()
        )
    }
}

data class RecordsScreenState(
    val recordsMap: Map<String, List<RecordListItem>> = emptyMap(),
    val singleSelectedRecordId: Long? = null,
    val selection: RecordSelection = RecordSelection(),
    val selectionGeneration: Long = 0L,
    val sortOrder: SortOrder = SortOrder.DateDesc,
    val showDeletedRecordsButton: Boolean = false,
    val showRecordPlaybackPanel: Boolean = false,
    val deletedRecordsCount: Int = 0,
    val isShowLoadingProgress: Boolean = false,
    val hasMoreData: Boolean = false,

    val filter: RecordsFilter = RecordsFilter(),
    val filterOptions: RecordsFilterOptions = RecordsFilterOptions(),
    val showFilterPanel: Boolean = false,

    /** True while the top bar shows the search input instead of the title and actions. */
    val isSearchActive: Boolean = false,
    val searchQuery: String = "",
    val searchInTranscripts: Boolean = false,
    val transcriptMatches: Map<Long, List<com.dimowner.audiorecorder.v2.transcription.LibraryTranscriptMatch>> = emptyMap(),

    val showRenameDialog: Boolean = false,
    val showEditDescriptionDialog: Boolean = false,
    val isSavingDescription: Boolean = false,
    val saveDescriptionToFile: Boolean = true,
    val showMoveToRecycleDialog: Boolean = false,
    val showMoveToRecycleMultipleDialog: Boolean = false,
    val showSaveAsDialog: Boolean = false,
    val showSaveAsMultipleDialog: Boolean = false,
    //Lost records
    val showLostRecordsDialog: Boolean = false,
    val lostRecords: List<Record> = emptyList(),
    //A record for which some operation requested (rename, save as, delete)
    val operationSelectedRecord: RecordListItem? = null,
    val activeRecord: RecordListItem? = null,
    val isRecording: Boolean = false,
    val recordedRecordId: Long = -1,
) {
    val selectedRecords: List<RecordListItem> get() = selection.records
}

data class RecordListItem(
    val recordId: Long,
    val name: String,
    val details: String,
    val duration: String,
    val added: Long,
    val isBookmarked: Boolean,
    val description: String = "",
    val format: String = "",
    val path: String = "",
    val durationMills: Long = 0,
)

internal sealed class RecordsScreenEvent {
    data class RecordInformationEvent(val recordInfo: RecordInfoState) : RecordsScreenEvent()
    data class RecordMovedToRecycleSnack(val recordId: Long, val recordName: String) :
        RecordsScreenEvent()
    data class FewRecordsMovedToRecycleSnack(val movedCount: Int, val expectedCount: Int) :
        RecordsScreenEvent()
    data class ShowErrorSnack(val message: String) : RecordsScreenEvent()
    data class ShowInfoSnack(val message: String) : RecordsScreenEvent()
    class StartPlayback(val recordId: Long, val timeMs: Long? = null) : RecordsScreenEvent()
    class StopPlayback : RecordsScreenEvent()
}

internal sealed class RecordsScreenAction {
    data object RefreshLibraryList : RecordsScreenAction()
    data class OnStartRecordsScreen(val showPlayPanel: Boolean) : RecordsScreenAction()
    data object OnStopRecordsScreen : RecordsScreenAction()
    data class UpdateListWithSortOrder(val sortOrderId: SortDropDownMenuItemId) : RecordsScreenAction()
    data class PlaySearchMatch(val record: RecordListItem, val timeMs: Long) : RecordsScreenAction()
    data class PlayFolder(val folderUri: String) : RecordsScreenAction()
    data class SearchTranscripts(val enabled: Boolean) : RecordsScreenAction()
    data object OpenSearch : RecordsScreenAction()
    data object CloseSearch : RecordsScreenAction()
    data class UpdateSearchQuery(val query: String) : RecordsScreenAction()
    data object ToggleFilterPanel : RecordsScreenAction()
    data class UpdateFilter(val filter: RecordsFilter) : RecordsScreenAction()
    data object ClearFilter : RecordsScreenAction()
    data class OnItemSelect(val record: RecordListItem) : RecordsScreenAction()
    data class PlayRecord(val record: RecordListItem) : RecordsScreenAction()
    data object StopRecordPlayback : RecordsScreenAction()
    data class BookmarkRecord(val recordId: Long, val addToBookmarks: Boolean) : RecordsScreenAction()
    data object BookmarkActiveRecord : RecordsScreenAction()
    data object PlayNextRecord : RecordsScreenAction()
    data object PlayPreviousRecord : RecordsScreenAction()
    data class ShareRecord(val recordId: Long) : RecordsScreenAction()
    data class ShowRecordInfo(val recordId: Long) : RecordsScreenAction()
    data class OnRenameRecordRequest(val record: RecordListItem) : RecordsScreenAction()
    data class OpenRecordWithAnotherApp(val recordId: Long) : RecordsScreenAction()
    data class OnSaveAsRequest(val record: RecordListItem) : RecordsScreenAction()
    data class OnMoveToRecycleRecordRequest(val record: RecordListItem) : RecordsScreenAction()
    data class MoveRecordToRecycle(val recordId: Long) : RecordsScreenAction()
    data class RestoreRecordFromRecycle(val recordId: Long) : RecordsScreenAction()
    data object OnMoveToRecycleRecordDismiss : RecordsScreenAction()
    data class SaveRecordAs(val recordId: Long) : RecordsScreenAction()
    data object OnSaveAsDismiss : RecordsScreenAction()
    data class RenameRecord(val recordId: Long, val newName: String) : RecordsScreenAction()
    data object OnRenameRecordDismiss : RecordsScreenAction()
    data class OnEditDescriptionRequest(val record: RecordListItem) : RecordsScreenAction()
    data class SaveRecordDescription(
        val recordId: Long,
        val description: String,
        val writeToFile: Boolean,
    ) : RecordsScreenAction()
    data object OnEditDescriptionDismiss : RecordsScreenAction()
    data class MultiSelectAddItem(val selectedRecord: RecordListItem) : RecordsScreenAction()
    data object MultiSelectCancel : RecordsScreenAction()
    data class RecordsMoved(val selectionGeneration: Long) : RecordsScreenAction()
    data class MultiSelectShare(val selectedRecords: List<RecordListItem>) : RecordsScreenAction()
    data object MultiSelectSaveAs : RecordsScreenAction()
    data object MultiSelectSaveAsRequest : RecordsScreenAction()
    data object MultiSelectSaveAsDismiss : RecordsScreenAction()
    data object MultiSelectMoveToRecycle : RecordsScreenAction()
    data object MultiSelectMoveToRecycleRequest : RecordsScreenAction()
    data object MultiSelectMoveToRecycleDismiss : RecordsScreenAction()
    data object DismissLostRecordsDialog : RecordsScreenAction()
    data object LoadNextPage : RecordsScreenAction()
}

internal fun Record.toRecordListItem(context: Context): RecordListItem {
    return RecordListItem(
        recordId = this.id,
        name = this.name,
        details = this.toInfoCombinedText(context),
        duration =  TimeUtils.formatTimeIntervalHourMinSec2(this.durationMills),
        added = this.added,
        isBookmarked = this.isBookmarked,
        description = this.description,
        format = this.format,
        path = this.path,
        durationMills = this.durationMills,
    )
}
