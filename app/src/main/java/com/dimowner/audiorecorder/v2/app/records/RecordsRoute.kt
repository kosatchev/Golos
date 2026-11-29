package com.dimowner.audiorecorder.v2.app.records

import androidx.compose.runtime.*
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dimowner.audiorecorder.v2.app.components.PlayerUiState
import com.dimowner.audiorecorder.v2.app.components.PlaybackAction
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.editing.AudioEditFeedback
import com.dimowner.audiorecorder.v2.library.*
import com.dimowner.audiorecorder.v2.transcription.TranscriptionViewModel

@Composable
internal fun RecordsRoute(onPopBackStack: () -> Unit, showRecordInfoScreen: (Long) -> Unit,
    showDeletedRecordsScreen: () -> Unit, showLostRecordsScreen: (List<Record>) -> Unit,
    uiState: RecordsScreenState, event: RecordsScreenEvent?, onAction: (RecordsScreenAction) -> Unit,
    playerState: PlayerUiState, onPlayerAction: (PlaybackAction) -> Unit,
    showAudioEditorScreen: (Long, String, Long, Long) -> Unit) {
    val transcripts: TranscriptionViewModel = hiltViewModel()
    val library: LibraryViewModel = hiltViewModel()
    val snapshot by library.library.snapshot.collectAsStateWithLifecycle()
    val folder by library.library.selectedFolder.collectAsStateWithLifecycle()
    val pending by library.library.pendingOnly.collectAsStateWithLifecycle()
    AudioEditFeedback { onPlayerAction(PlaybackAction.Reload); onAction(RecordsScreenAction.RefreshLibraryList) }
    RecordsScreen(onPopBackStack, showRecordInfoScreen, showDeletedRecordsScreen, showLostRecordsScreen,
        uiState, event, onAction, playerState, onPlayerAction,
        transcriptionVm = transcripts, librarySnapshot = snapshot, libraryFolderFilter = folder, pendingOnly = pending,
        onDeleteFolder = { library.deleteFolder(it) {} }, onRecordInto = library::recordInto, onLibraryRefresh = { library.refresh() },
        libraryControls = { LibraryControls(onChanged = { onAction(RecordsScreenAction.RefreshLibraryList) }) },
        moveDialog = { ids, dismiss, moved -> LibraryMoveRecordsDialog(ids, dismiss, moved) },
        showAudioEditorScreen = showAudioEditorScreen)
}
