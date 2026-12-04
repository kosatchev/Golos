package com.dimowner.audiorecorder.v2.navigation

import androidx.compose.runtime.*
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dimowner.audiorecorder.v2.app.home.*
import com.dimowner.audiorecorder.v2.app.records.*
import com.dimowner.audiorecorder.v2.app.editor.*
import com.dimowner.audiorecorder.v2.app.components.*
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.transcription.TranscriptInteractionSnapshot
import kotlinx.coroutines.flow.SharedFlow

/** Destination wiring is separate from the NavHost's identity, back and session policy. */
open class RecorderScreens {
    @Composable open fun Home(showRecordsScreen: () -> Unit, showSettingsScreen: () -> Unit,
        showRecordInfoScreen: (Long) -> Unit, showLostRecordsScreen: (Record) -> Unit,
        uiState: HomeScreenState, event: SharedFlow<HomeScreenEvent?>, onAction: (HomeScreenAction) -> Unit,
        showAudioEditorScreen: (PlayerEditorSession) -> Unit,
        initialTranscriptInteraction: TranscriptInteractionSnapshot,
        onTranscriptState: (Long, TranscriptInteractionSnapshot) -> Unit) {
        HomeRoute(showRecordsScreen, showSettingsScreen, showRecordInfoScreen, showLostRecordsScreen,
            uiState, event, onAction, showAudioEditorScreen, initialTranscriptInteraction, onTranscriptState)
    }
    @Composable open fun Records(onPopBackStack: () -> Unit, showRecordInfoScreen: (Long) -> Unit,
        showDeletedRecordsScreen: () -> Unit, showLostRecordsScreen: (List<Record>) -> Unit,
        playerState: PlayerUiState, onPlayerAction: (PlaybackAction) -> Unit,
        showAudioEditorScreen: (Long, String, Long, Long) -> Unit) {
        val vm: RecordsViewModel = hiltViewModel()
        val event by vm.event.collectAsStateWithLifecycle(null)
        RecordsRoute(onPopBackStack, showRecordInfoScreen, showDeletedRecordsScreen, showLostRecordsScreen,
            vm.state.value, event, vm::onAction, playerState, onPlayerAction, showAudioEditorScreen)
    }
    @Composable open fun Editor(onBack: (Long) -> Unit, onSaved: () -> Unit, initialSession: PlayerEditorSession?,
        onSettings: () -> Unit) {
        AudioEditorRoute(onBack, onSaved, initialSession, onSettings)
    }
}
