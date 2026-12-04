package com.dimowner.audiorecorder.v2.app.home

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dimowner.audiorecorder.v2.app.editor.PlayerEditorSession
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.editing.AudioEditFeedback
import com.dimowner.audiorecorder.v2.library.LibraryViewModel
import com.dimowner.audiorecorder.v2.transcription.*
import kotlinx.coroutines.flow.SharedFlow

@Composable
internal fun HomeRoute(showRecordsScreen: () -> Unit, showSettingsScreen: () -> Unit,
    showRecordInfoScreen: (Long) -> Unit, showLostRecordsScreen: (Record) -> Unit,
    uiState: HomeScreenState, event: SharedFlow<HomeScreenEvent?>, onAction: (HomeScreenAction) -> Unit,
    showAudioEditorScreen: (PlayerEditorSession) -> Unit,
    initialTranscriptInteraction: TranscriptInteractionSnapshot,
    onTranscriptState: (Long, TranscriptInteractionSnapshot) -> Unit) {
    com.dimowner.audiorecorder.v2.data.export.FragmentShareFeedback()
    val transcripts: TranscriptionViewModel = hiltViewModel()
    val bookmarks: BookmarksViewModel = hiltViewModel()
    val library: LibraryViewModel = hiltViewModel()
    val snapshot by library.library.snapshot.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val directories = remember(context) { privateRecordingDirectories(context) }
    LaunchedEffect(uiState.recordId, uiState.recordPath) { bookmarks.load(uiState.recordId) }
    AudioEditFeedback { onAction(HomeScreenAction.ReloadEditedRecord) }
    HomeScreen(showRecordsScreen, showSettingsScreen, showRecordInfoScreen, showLostRecordsScreen,
        uiState, event, onAction, showAudioEditorScreen, transcripts,
        bookmarksVm = bookmarks, canSaveAs = !snapshot.externalMode && !isSharedRecording(uiState.recordPath, directories),
        initialTranscriptInteraction = initialTranscriptInteraction, onTranscriptState = onTranscriptState)
}
