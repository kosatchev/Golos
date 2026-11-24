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

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.ComposableLifecycle
import com.dimowner.audiorecorder.v2.app.DeleteDialog
import com.dimowner.audiorecorder.v2.app.EditDescriptionDialog
import com.dimowner.audiorecorder.v2.app.isDescriptionFileWriteSupported
import com.dimowner.audiorecorder.v2.app.RenameAlertDialog
import com.dimowner.audiorecorder.v2.app.SaveAsDialog
import com.dimowner.audiorecorder.v2.app.components.MAX_CONTENT_WIDTH_WIDE
import com.dimowner.audiorecorder.v2.app.components.TouchPanel
import com.dimowner.audiorecorder.v2.app.getTestWaveformData
import com.dimowner.audiorecorder.v2.app.home.HomeScreenAction
import com.dimowner.audiorecorder.v2.app.home.HomeScreenState
import com.dimowner.audiorecorder.v2.app.lostrecords.LostRecordsDialog
import com.dimowner.audiorecorder.v2.app.records.models.RecordDropDownMenuItemId
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.library.LibraryMoveRecordsDialog
import com.dimowner.audiorecorder.v2.library.LibrarySnapshot
import com.dimowner.audiorecorder.v2.library.LibraryViewModel
import com.dimowner.audiorecorder.v2.library.canMoveRecord
import com.dimowner.audiorecorder.v2.library.rootLabel
import com.dimowner.audiorecorder.v2.transcription.*
import com.google.gson.Gson
import kotlinx.coroutines.launch
import timber.log.Timber

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecordsScreen(
    onPopBackStack: () -> Unit,
    showRecordInfoScreen: (String) -> Unit,
    showDeletedRecordsScreen: () -> Unit,
    showLostRecordsScreen: (List<Record>) -> Unit,
    uiState: RecordsScreenState,
    event: RecordsScreenEvent?,
    onAction: (RecordsScreenAction) -> Unit,
    uiHomeState: HomeScreenState,
    onHomeAction: (HomeScreenAction) -> Unit,
    showAudioEditorScreen: (String, Long) -> Unit = { _, _ -> },
) {
    // Get a CoroutineScope tied to the Composable
    val coroutineScope = rememberCoroutineScope()

    val context = LocalContext.current
    com.dimowner.audiorecorder.v2.editing.AudioEditFeedback {
        onHomeAction(HomeScreenAction.ReloadEditedRecord)
        onAction(RecordsScreenAction.RefreshLibraryList)
    }
    val privateDirectories = remember(context) { privateRecordingDirectories(context) }
    val transcriptionVm = if (LocalInspectionMode.current) null else hiltViewModel<TranscriptionViewModel>()
    var expandedTranscripts by rememberSaveable { mutableStateOf(emptyList<Long>()) }
    val libraryViewModel = if (LocalInspectionMode.current) null else hiltViewModel<LibraryViewModel>()
    val librarySnapshot = libraryViewModel?.library?.snapshot?.collectAsState()?.value ?: LibrarySnapshot()
    val libraryFolderFilter = libraryViewModel?.library?.selectedFolder?.collectAsState()?.value
    val pendingOnly = libraryViewModel?.library?.pendingOnly?.collectAsState()?.value ?: false
    var collapsedCategories by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val recordingCategories = remember(uiState.recordsMap, librarySnapshot.folders, librarySnapshot.entries,
        uiState.filter, uiState.searchQuery, libraryFolderFilter, pendingOnly) {
        buildRecordingTree(uiState.recordsMap.values.flatten(), librarySnapshot.folders, librarySnapshot.entries,
            includeEmpty = uiState.searchQuery.isBlank() && uiState.filter.isEmpty && !pendingOnly,
            selectedFolder = libraryFolderFilter)
    }
    val treeRows = remember(recordingCategories, collapsedCategories, uiState.searchQuery) {
        flattenRecordingTree(recordingCategories,
            if (uiState.searchQuery.isNotBlank()) emptySet() else collapsedCategories.toSet())
    }
    var moveRecordIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    if (moveRecordIds.isNotEmpty()) LibraryMoveRecordsDialog(moveRecordIds,
        onDismiss = { moveRecordIds = emptyList() },
        onMoved = { onAction(RecordsScreenAction.MultiSelectCancel) })
    if (transcriptionVm?.error?.isNotEmpty() == true) AlertDialog(onDismissRequest = transcriptionVm::dismissError,
        text = { Text(transcriptionVm.error) }, confirmButton = {
            TextButton(onClick = transcriptionVm::dismissError) { Text(stringResource(R.string.library_done)) }
        })

    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val recordMovedToTrashMessage = if (event is RecordsScreenEvent.RecordMovedToRecycleSnack) {
        stringResource(R.string.msg_recording_moved_to_trash, event.recordName)
    } else ""
    val undoLabel = stringResource(R.string.action_undo)
    val fewRecordsMovedMessage = if (event is RecordsScreenEvent.FewRecordsMovedToRecycleSnack) {
        stringResource(R.string.msg_few_recordings_moved_to_trash, event.movedCount, event.expectedCount)
    } else ""

    ComposableLifecycle { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> {
                Timber.d("RecordsScreen: On Start")
                onAction(RecordsScreenAction.OnStartRecordsScreen(
                    showPlayPanel = uiHomeState.waveformState.progressMills > 0)
                )
            }
            Lifecycle.Event.ON_STOP -> {
                Timber.d("RecordsScreen: On Stop")
                onAction(RecordsScreenAction.OnStopRecordsScreen)
            }
            else -> {}
        }
    }
    LaunchedEffect(key1 = event) {
        when (event) {
            is RecordsScreenEvent.StartPlayback -> {
                if (uiState.showRecordPlaybackPanel && uiState.activeRecord?.recordId == event.recordId) {
                    onHomeAction(HomeScreenAction.LoadActiveRecordAndPlay)
                }
            }
            is RecordsScreenEvent.StopPlayback -> onHomeAction(HomeScreenAction.OnStopClick)
            is RecordsScreenEvent.RecordInformationEvent -> {
                val json = Uri.encode(Gson().toJson(event.recordInfo))
                Timber.v("ON EVENT: ShareRecord json = $json")
                showRecordInfoScreen(json)
            }
            is RecordsScreenEvent.RecordMovedToRecycleSnack -> {
                scope.launch {
                    val result = snackbarHostState
                        .showSnackbar(
                            message = recordMovedToTrashMessage,
                            actionLabel = undoLabel,
                            duration = SnackbarDuration.Short
                        )
                    when (result) {
                        SnackbarResult.ActionPerformed -> {
                            onAction(RecordsScreenAction.RestoreRecordFromRecycle(event.recordId))
                        }
                        SnackbarResult.Dismissed -> {
                            /* Handle snackbar dismissed */
                        }
                    }
                }
            }
            is RecordsScreenEvent.FewRecordsMovedToRecycleSnack -> {
                scope.launch {
                    snackbarHostState
                        .showSnackbar(
                            message = fewRecordsMovedMessage,
                            duration = SnackbarDuration.Short
                        )
                }
            }
            is RecordsScreenEvent.ShowInfoSnack -> {
                scope.launch {
                    snackbarHostState
                        .showSnackbar(
                            message = event.message,
                            duration = SnackbarDuration.Short
                        )
                }
            }
            is RecordsScreenEvent.ShowErrorSnack -> {
                scope.launch {
                    snackbarHostState
                        .showSnackbar(
                            message = event.message,
                            duration = SnackbarDuration.Short
                        )
                }
            }

            else -> {
                Timber.v("ON EVENT: Unknown")
                //Do nothing
            }
        }
    }

    // While searching, system back leaves search mode instead of leaving the screen.
    BackHandler(enabled = uiState.isSearchActive) {
        onAction(RecordsScreenAction.CloseSearch)
    }

    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    val listState = rememberLazyListState()

    val shouldLoadMore = remember {
        derivedStateOf {
            val lastVisibleItem = listState.layoutInfo.visibleItemsInfo.lastOrNull()
            lastVisibleItem != null &&
                    lastVisibleItem.index >= listState.layoutInfo.totalItemsCount - 4
        }
    }

    LaunchedEffect(shouldLoadMore.value) {
        if (shouldLoadMore.value && uiState.hasMoreData) {
            onAction(RecordsScreenAction.LoadNextPage)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            if (uiState.isSearchActive && uiState.selectedRecords.isEmpty()) {
                RecordsSearchTopBar(
                    query = uiState.searchQuery,
                    onQueryChange = { query ->
                        onAction(RecordsScreenAction.UpdateSearchQuery(query))
                    },
                    onCloseSearch = { onAction(RecordsScreenAction.CloseSearch) },
                )
            } else if (uiState.selectedRecords.isEmpty()) {
                ScrollableRecordsTopBar(
                    stringResource(id = R.string.records),
                    uiState.sortOrder.toText(context),
                    filterActiveCount = uiState.filter.activeCount,
                    onBackPressed = { onPopBackStack() },
                    onFilterClick = {
                        onAction(RecordsScreenAction.ToggleFilterPanel)
                    },
                    onSortItemClick = { order ->
                        onAction(RecordsScreenAction.UpdateListWithSortOrder(order))
                    },
                    onSearchClick = {
                        onAction(RecordsScreenAction.OpenSearch)
                    },
                    transcriptionCancel = { TranscriptionCancelButton(transcriptionVm) },
                    speechSettings = { TranscriptionQueueSettings(transcriptionVm, enabled = !uiState.isRecording) },
                    scrollBehavior = scrollBehavior
                )
            } else {
                MultiSelectTopBar(
                    selectedItemsCount = uiState.selectedRecords.size,
                    onCancelClick = { onAction(RecordsScreenAction.MultiSelectCancel) },
                    onShareClick = {
                        onAction(RecordsScreenAction.MultiSelectShare(uiState.selectedRecords))
                    },
                    onDownloadClick = {
                        if (librarySnapshot.externalMode || uiState.selectedRecords.any { isSharedRecording(it.path, privateDirectories) }) {
                            moveRecordIds = uiState.selectedRecords.map { it.recordId }
                        } else onAction(RecordsScreenAction.MultiSelectSaveAsRequest)
                    },
                    onDeleteClick = {
                        onAction(RecordsScreenAction.MultiSelectMoveToRecycleRequest)
                    },
                    moveToFolder = librarySnapshot.externalMode || uiState.selectedRecords.any { isSharedRecording(it.path, privateDirectories) },
                    fileActionEnabled = !(librarySnapshot.externalMode || uiState.selectedRecords.any { isSharedRecording(it.path, privateDirectories) }) ||
                        uiState.selectedRecords.all { librarySnapshot.canMoveRecord(it.recordId) },
                )
            }

        }
    ) { innerPadding ->
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // Keep list content readable on large screens instead of stretching edge-to-edge.
                    .wrapContentWidth(Alignment.CenterHorizontally)
                    .widthIn(max = MAX_CONTENT_WIDTH_WIDE)
                    .fillMaxSize(),
                contentAlignment = Alignment.BottomStart,
            ) {
                if (uiState.isShowLoadingProgress && uiState.recordsMap.isEmpty()) {
                    // Full-screen loading indicator on initial load
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                } else if (!uiState.isShowLoadingProgress && uiState.recordsMap.isEmpty() && recordingCategories.isEmpty()) {
                    // Empty state
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            painter = painterResource(
                                id = if (uiState.searchQuery.isNotEmpty()) {
                                    R.drawable.ic_search
                                } else {
                                    R.drawable.ic_audiotrack_64
                                }
                            ),
                            contentDescription = null,
                            modifier = Modifier.size(72.dp),
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = when {
                                uiState.searchQuery.isNotEmpty() -> stringResource(
                                    R.string.no_search_results, uiState.searchQuery
                                )
                                uiState.filter.bookmarkedOnly -> stringResource(R.string.no_bookmarks)
                                else -> stringResource(R.string.no_records)
                            },
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.titleLarge,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                Column(modifier = Modifier.fillMaxSize()) {
                    com.dimowner.audiorecorder.v2.library.LibraryControls(onChanged = { onAction(RecordsScreenAction.RefreshLibraryList) })
                    TranscriptionQueueStrip(transcriptionVm)
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        if (uiState.showDeletedRecordsButton) {
                            item(key = "trash_button") {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { showDeletedRecordsScreen() },
                                ) {
                                    Column {
                                        HorizontalDivider(
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                                        )
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                                        ) {
                                            Icon(
                                                painter = painterResource(id = R.drawable.ic_delete),
                                                contentDescription = null,
                                                modifier = Modifier.size(24.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Text(
                                                text = stringResource(R.string.trash),
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.weight(1f),
                                                fontSize = 18.sp,
                                            )
                                        }
                                        HorizontalDivider(
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                                        )
                                    }
                                }
                            }
                        }
                        items(treeRows, key = { it.key }, contentType = { if (it is RecordingTreeRow.Category) "category" else "record" }) { node ->
                            when (node) {
                                is RecordingTreeRow.Category -> {
                                    val category = node.category
                                    val folder = librarySnapshot.folders.firstOrNull {
                                        it.rootUri == category.rootUri && it.path == category.path
                                    }
                                    RecordingCategoryView(
                                        name = if (category.rootUri == null) stringResource(R.string.library_private)
                                            else if (category.path.isEmpty()) rootLabel(category.rootUri)
                                            else category.path.substringAfterLast('/'),
                                        depth = node.depth,
                                        isRecordingFolder = if (category.rootUri == null) !librarySnapshot.externalMode
                                            else librarySnapshot.externalMode && folder?.uri == librarySnapshot.recordingFolder,
                                        expanded = category.key !in collapsedCategories || uiState.searchQuery.isNotBlank(),
                                        onClick = {
                                            collapsedCategories = if (category.key in collapsedCategories)
                                                collapsedCategories - category.key else collapsedCategories + category.key
                                        },
                                        onDelete = if (folder != null && folder.depth > 0 && !librarySnapshot.busy)
                                            ({ libraryViewModel?.deleteFolder(folder.uri) {} }) else null,
                                        onRecordHere = if (folder != null && !librarySnapshot.busy)
                                            ({ libraryViewModel?.recordInto(folder.uri) }) else null,
                                    )
                                }
                                is RecordingTreeRow.Recording -> {
                                    val record = node.record
                                    RecordTranscript(record.recordId, transcriptionVm) { transcript ->
                                    Column(Modifier.animateItem().padding(start = (node.depth.coerceAtMost(4) * 12).dp)) {
                                        if (record.recordId != uiState.recordedRecordId) {
                                            com.dimowner.audiorecorder.v2.library.LibraryRecordStatus(record.recordId)
                                        }
                                        RecordListItemView(
                                            name = record.name,
                                            details = record.details,
                                            duration = record.duration,
                                            description = record.description,
                                            isBookmarked = record.isBookmarked,
                                            isSelected = record.recordId == uiState.singleSelectedRecordId
                                                    || uiState.selectedRecords.any { it.recordId == record.recordId },
                                            isShowMenuButton = uiState.selectedRecords.isEmpty()
                                                    && record.recordId != uiState.recordedRecordId,
                                            canMoveToFolder = librarySnapshot.canMoveRecord(record.recordId),
                                            canSaveAs = !librarySnapshot.externalMode && !isSharedRecording(record.path, privateDirectories),
                                            canDeleteText = transcript?.let { it.state == Transcript.DONE || it.hasText } == true,
                                            transcriptionProgress = transcript?.takeIf { it.active }?.progress?.div(100f),
                                            transcriptionPreparing = transcript?.phase == "preparing",
                                            transcriptionAction = if (transcriptionVm != null &&
                                                (record.durationMills > 0 && record.recordId != uiState.recordedRecordId || transcript != null)) ({
                                                TranscriptionRecordAction(transcript, enabled = !uiState.isRecording,
                                                    expanded = record.recordId in expandedTranscripts,
                                                    onRead = { expandedTranscripts = if (record.recordId in expandedTranscripts)
                                                        expandedTranscripts - record.recordId else expandedTranscripts + record.recordId },
                                                    onStart = { transcriptionVm.start(record.recordId) },
                                                    onCancel = { transcriptionVm.cancel(record.recordId) })
                                            }) else null,
                                            onClickItem = {
                                                if (!uiState.isRecording) {
                                                    if (uiState.selectedRecords.isEmpty()) {
                                                        onAction(RecordsScreenAction.OnItemSelect(record))
                                                    } else {
                                                        onAction(RecordsScreenAction.MultiSelectAddItem(record))
                                                    }
                                                }
                                            },
                                            onClickPlay = { onAction(RecordsScreenAction.PlayRecord(record)) },
                                            onClickStop = { onAction(RecordsScreenAction.StopRecordPlayback) },
                                            showStop = uiState.showRecordPlaybackPanel && uiState.activeRecord?.recordId == record.recordId,
                                            playbackEnabled = !uiState.isRecording && record.recordId != uiState.recordedRecordId &&
                                                (uiState.selectedRecords.isEmpty() ||
                                                    uiState.showRecordPlaybackPanel && uiState.activeRecord?.recordId == record.recordId),
                                            onLongClickItem = {
                                                if (!uiState.isRecording) {
                                                    onAction(RecordsScreenAction.MultiSelectAddItem(record))
                                                }
                                            },
                                            onClickBookmark = { isBookmarked ->
                                                onAction(
                                                    RecordsScreenAction.BookmarkRecord(
                                                        record.recordId,
                                                        isBookmarked
                                                    )
                                                )
                                            },
                                            onClickMenu = {
                                                when (it) {
                                                    RecordDropDownMenuItemId.EDIT_AUDIO -> {
                                                        if (!uiState.isRecording && record.durationMills > 0) {
                                                            val position = if (record.path == uiHomeState.recordPath)
                                                                uiHomeState.waveformState.progressMills else 0L
                                                            showAudioEditorScreen(record.path, position)
                                                        }
                                                    }
                                                    RecordDropDownMenuItemId.SHARE -> {
                                                        onAction(RecordsScreenAction.ShareRecord(record.recordId))
                                                    }

                                                    RecordDropDownMenuItemId.INFORMATION -> {
                                                        onAction(RecordsScreenAction.ShowRecordInfo(record.recordId))
                                                    }

                                                    RecordDropDownMenuItemId.RENAME -> {
                                                        onAction(
                                                            RecordsScreenAction.OnRenameRecordRequest(
                                                                record
                                                            )
                                                        )
                                                    }

                                                    RecordDropDownMenuItemId.DESCRIPTION -> {
                                                        onAction(
                                                            RecordsScreenAction.OnEditDescriptionRequest(
                                                                record
                                                            )
                                                        )
                                                    }

                                                    RecordDropDownMenuItemId.OPEN_WITH -> {
                                                        onAction(
                                                            RecordsScreenAction.OpenRecordWithAnotherApp(
                                                                record.recordId
                                                            )
                                                        )
                                                    }

                                                    RecordDropDownMenuItemId.SAVE_AS -> {
                                                        onAction(RecordsScreenAction.OnSaveAsRequest(record))
                                                    }

                                                    RecordDropDownMenuItemId.MOVE_TO_FOLDER -> {
                                                        moveRecordIds = listOf(record.recordId)
                                                    }

                                                    RecordDropDownMenuItemId.DELETE_TEXT -> {
                                                        expandedTranscripts = expandedTranscripts - record.recordId
                                                        transcriptionVm?.deleteText(record.recordId)
                                                    }
                                                    RecordDropDownMenuItemId.DELETE -> {
                                                        onAction(
                                                            RecordsScreenAction.OnMoveToRecycleRecordRequest(
                                                                record
                                                            )
                                                        )
                                                    }
                                                }
                                            },
                                            onClickDescription = {
                                                if (!uiState.isRecording) {
                                                    onAction(
                                                        RecordsScreenAction.OnEditDescriptionRequest(record)
                                                    )
                                                }
                                            },
                                        )
                                        if (transcript?.error?.isNotEmpty() == true || transcript?.fileError?.isNotEmpty() == true) {
                                            Text(transcript.error.ifEmpty { transcript.fileError }, color = MaterialTheme.colorScheme.error,
                                                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
                                        }
                                        if (transcript?.fileError?.isNotEmpty() == true && transcriptionVm != null) {
                                            TextButton(onClick = { transcriptionVm.retryFile(record.recordId) }) {
                                                Text(stringResource(R.string.transcription_retry_file))
                                            }
                                        }
                                        if (record.recordId in expandedTranscripts && transcript?.state == Transcript.DONE && transcriptionVm != null) {
                                            key(transcript.textPath) { TranscriptTextPanel(record.recordId, record.name, transcriptionVm) }
                                        }
                                    }
                                }
                                }
                            }
                        }
                        if (uiState.hasMoreData && !uiState.isShowLoadingProgress) {
                            item(key = "load_more") {
                                TextButton(onClick = { onAction(RecordsScreenAction.LoadNextPage) },
                                    modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.library_load_more))
                                }
                            }
                        }
                        // Add bottom spacing when TouchPanel is visible so the last items
                        // are not covered by the playback panel overlay
                        if (uiState.isShowLoadingProgress && uiState.recordsMap.isNotEmpty()) {
                            item(key = "loading_indicator") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    CircularProgressIndicator()
                                }
                            }
                        }
                        if (uiState.showRecordPlaybackPanel) {
                            item(key = "bottom_spacer") {
                                Spacer(modifier = Modifier.height(225.dp))
                            }
                        }
                    }
                    if (uiState.showMoveToRecycleDialog) {
                        uiState.operationSelectedRecord?.let { record ->
                            DeleteDialog(
                                dialogText = stringResource(id = R.string.move_record_to_trash, record.name),
                                onAcceptClick = {
                                    onAction(RecordsScreenAction.MoveRecordToRecycle(record.recordId))
                                }, onDismissClick = {
                                    onAction(RecordsScreenAction.OnMoveToRecycleRecordDismiss)
                                }
                            )
                        }
                    } else if (uiState.showSaveAsDialog) {
                        uiState.operationSelectedRecord?.let { record ->
                            SaveAsDialog(
                                dialogText = stringResource(
                                    id = R.string.record_name_will_be_copied_into_downloads,
                                    record.name),
                                onAcceptClick = {
                                    onAction(RecordsScreenAction.SaveRecordAs(record.recordId))
                                }, onDismissClick = {
                                    onAction(RecordsScreenAction.OnSaveAsDismiss)
                                }
                            )
                        }
                    } else if (uiState.showRenameDialog) {
                        uiState.operationSelectedRecord?.let { record ->
                            RenameAlertDialog(record.name, onAcceptClick = {
                                onAction(RecordsScreenAction.RenameRecord(record.recordId, it))
                            }, onDismissClick = {
                                onAction(RecordsScreenAction.OnRenameRecordDismiss)
                            })
                        }
                    } else if (uiState.showEditDescriptionDialog) {
                        uiState.operationSelectedRecord?.let { record ->
                            EditDescriptionDialog(
                                initialDescription = record.description,
                                initialWriteToFile = uiState.saveDescriptionToFile,
                                isWriteToFileSupported = isDescriptionFileWriteSupported(record.format, record.path),
                                onAcceptClick = { description, writeToFile ->
                                    onAction(
                                        RecordsScreenAction.SaveRecordDescription(
                                            record.recordId, description, writeToFile
                                        )
                                    )
                                },
                                onDismissClick = {
                                    onAction(RecordsScreenAction.OnEditDescriptionDismiss)
                                }
                            )
                        }
                    } else if (uiState.showMoveToRecycleMultipleDialog) {
                        val count = uiState.selectedRecords.size
                        val titleText = pluralStringResource(
                            id = R.plurals.delete_selected_records,
                            count = count, count)
                        DeleteDialog(titleText, onAcceptClick = {
                            onAction(RecordsScreenAction.MultiSelectMoveToRecycle)
                        }, onDismissClick = {
                            onAction(RecordsScreenAction.MultiSelectMoveToRecycleDismiss)
                        })
                    } else if (uiState.showSaveAsMultipleDialog) {
                        val count = uiState.selectedRecords.size
                        val titleText = pluralStringResource(
                            id = R.plurals.download_selected_records,
                            count = count, count)

                        SaveAsDialog(titleText,
                            onAcceptClick = {
                                onAction(RecordsScreenAction.MultiSelectSaveAs)
                            }, onDismissClick = {
                                onAction(RecordsScreenAction.MultiSelectSaveAsDismiss)
                            }
                        )
                    }
                    if (uiState.showLostRecordsDialog) {
                        LostRecordsDialog(
                            onDismiss = {
                                onAction(RecordsScreenAction.DismissLostRecordsDialog)
                            },
                            onDetailsClick = {
                                onAction(RecordsScreenAction.DismissLostRecordsDialog)
                                showLostRecordsScreen(uiState.lostRecords)
                            }
                        )
                    }
                }
                if (!uiState.isRecording) {
                    TouchPanel(
                        showRecordPlaybackPanel = uiState.showRecordPlaybackPanel,
                        onExpandClick = onPopBackStack,
                        uiHomeState = uiHomeState,
                        isBookmarked = uiState.activeRecord?.isBookmarked ?: false,
                        onProgressChange = {
                            onHomeAction(
                                HomeScreenAction.OnProgressBarStateChange(
                                    it
                                )
                            )
                        },
                        onSeekStart = { onHomeAction(HomeScreenAction.OnSeekStart) },
                        onSeekProgress = { onHomeAction(HomeScreenAction.OnSeekProgress(it)) },
                        onSeekEnd = { onHomeAction(HomeScreenAction.OnSeekEnd(it)) },
                        onPlayClick = { onHomeAction(HomeScreenAction.OnPlayClick) },
                        onStopClick = {
                            coroutineScope.launch {
                                onHomeAction(HomeScreenAction.OnStopClick)
                            }
                        },
                        onPauseClick = { onHomeAction(HomeScreenAction.OnPauseClick) },
                        onPlaybackSpeedClick = {
                            onHomeAction(HomeScreenAction.OnPlaybackSpeedClick(it))
                        },
                        onBookmarkClick = {
                            onAction(RecordsScreenAction.BookmarkActiveRecord)
                        },
                        onPrevClick = {
                            onAction(RecordsScreenAction.PlayPreviousRecord)
                            onHomeAction(HomeScreenAction.LoadActiveRecordAndPlay)
                        },
                        onNextClick = {
                            onAction(RecordsScreenAction.PlayNextRecord)
                            onHomeAction(HomeScreenAction.LoadActiveRecordAndPlay)
                        },
                    )
                }
            }
        }
    }

        // Filter panel overlay. Rendered above the Scaffold (and its top bar) so the panel,
        // styled and dragged like the playback TouchPanel, slides down from the top edge and
        // overlays both the top bar and the list. Padded by the status bar so it sits below it.
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.statusBars)
                .widthIn(max = MAX_CONTENT_WIDTH_WIDE)
                .fillMaxWidth()
        ) {
            RecordsFilterTouchPanel(
                visible = uiState.showFilterPanel && uiState.selectedRecords.isEmpty(),
                filter = uiState.filter,
                filterOptions = uiState.filterOptions,
                onFilterChange = { newFilter ->
                    onAction(RecordsScreenAction.UpdateFilter(newFilter))
                },
                onClear = {
                    onAction(RecordsScreenAction.ClearFilter)
                },
                onDismiss = {
                    onAction(RecordsScreenAction.ToggleFilterPanel)
                },
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
fun RecordsScreenPreview() {
    RecordsScreen({}, {}, {}, {},
        RecordsScreenState(
            recordsMap = mapOf(
                Pair("Today", listOf(
                    RecordListItem(
                        recordId = 1,
                        name = "Test record 1",
                        details = "1.5 MB, mp4, 192 kbps, 48 kHz",
                        duration = "3:15",
                        added = 100000000,
                        isBookmarked = true
                    ),
                    RecordListItem(
                        recordId = 2,
                        name = "Test record 2",
                        details = "4.5 MB, mp3, 128 kbps, 32 kHz",
                        duration = "8:15",
                        added = 0,
                        isBookmarked = false
                    )
                ))
            ),
            showDeletedRecordsButton = true,
            showRenameDialog = false,
            showMoveToRecycleDialog = false,
            showSaveAsDialog = false,
            operationSelectedRecord = RecordListItem(
                recordId = 2,
                name = "Test record 2",
                details = "4.5 MB, mp3, 128 kbps, 32 kHz",
                duration = "8:15",
                added = 0,
                isBookmarked = false
            )
        ),
        null, {},
        uiHomeState = HomeScreenState(
            waveformState = getTestWaveformData(),
            startTime = "00:00",
            endTime = "3:42",
            time = "1:51",
            recordName = "Test Record Name",
            recordInfo = "1.5 MB, mp4, 192 kbps, 48 kHz",
            isStopRecordingButtonAvailable = true,
        ),
        onHomeAction = {}
    )
}

@Preview(showBackground = true)
@Composable
fun RecordsScreenEmptyPreview() {
    RecordsScreen({}, {}, {}, {},
        RecordsScreenState(),
        null, {},
        uiHomeState = HomeScreenState(),
        onHomeAction = {}
    )
}


@Preview(showBackground = true)
@Composable
fun RecordsScreenLoadingPreview() {
    RecordsScreen({}, {}, {}, {},
        RecordsScreenState(isShowLoadingProgress = true),
        null, {},
        uiHomeState = HomeScreenState(),
        onHomeAction = {}
    )
}

@Preview(showBackground = true)
@Composable
fun RecordsScreenWithPlaybackPanelPreview() {
    RecordsScreen({}, {}, {}, {},
        RecordsScreenState(
            recordsMap = mapOf(
                Pair("Today", listOf(
                    RecordListItem(
                        recordId = 1,
                        name = "Test record 1",
                        details = "1.5 MB, mp4, 192 kbps, 48 kHz",
                        duration = "3:15",
                        added = 100000000,
                        isBookmarked = true
                    ),
                    RecordListItem(
                        recordId = 2,
                        name = "Test record 2",
                        details = "4.5 MB, mp3, 128 kbps, 32 kHz",
                        duration = "8:15",
                        added = 0,
                        isBookmarked = false
                    )
                ))
            ),
            showDeletedRecordsButton = true,
            showRecordPlaybackPanel = true,
            activeRecord = RecordListItem(
                recordId = 1,
                name = "Test record 1",
                details = "1.5 MB, mp4, 192 kbps, 48 kHz",
                duration = "3:15",
                added = 100000000,
                isBookmarked = true
            ),
        ),
        null, {},
        uiHomeState = HomeScreenState(
            waveformState = getTestWaveformData(),
            startTime = "00:00",
            endTime = "3:15",
            time = "1:30",
            recordName = "Test record 1",
            recordInfo = "1.5 MB, mp4, 192 kbps, 48 kHz",
            isStopRecordingButtonAvailable = false,
            showPause = true,
        ),
        onHomeAction = {}
    )
}
