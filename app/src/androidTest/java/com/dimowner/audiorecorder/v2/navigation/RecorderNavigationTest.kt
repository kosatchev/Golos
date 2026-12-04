package com.dimowner.audiorecorder.v2.navigation

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.test.espresso.Espresso
import com.dimowner.audiorecorder.v2.app.AppLaunchViewModel
import com.dimowner.audiorecorder.v2.audio.RecordingOwnership
import com.dimowner.audiorecorder.v2.data.PrefsV2
import io.mockk.every
import io.mockk.mockk
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.dimowner.audiorecorder.v2.app.home.*
import com.dimowner.audiorecorder.v2.app.editor.PlayerEditorSession
import com.dimowner.audiorecorder.v2.app.components.*
import com.dimowner.audiorecorder.v2.audio.PlaybackInterval
import com.dimowner.audiorecorder.v2.data.model.*
import com.dimowner.audiorecorder.v2.transcription.TranscriptInteractionSnapshot
import com.dimowner.audiorecorder.v2.theme.AppTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Exercises the production NavHost/session policy with destination UI isolated from user data. */
class RecorderNavigationTest {
    @get:Rule val compose = createComposeRule()
    private val text = TranscriptInteractionSnapshot(true, "ёж & звук", true, true, 3)
    private val session = PlayerEditorSession(7, "content://provider/a%2Fb/ёж.wav", 6000, 2400,
        1000, 4000, true, 2f, PlaybackSpeed.X1_5, text)
    private val home = object : HomePresentation {
        override val state = mutableStateOf(HomeScreenState(recordId = 7, recordPath = session.path,
            playbackZoom = session.zoom, playbackSpeed = session.speed,
            playbackInterval = PlaybackInterval(session.path, 6000, 1000, 4000, true)))
        override val event = MutableSharedFlow<HomeScreenEvent?>()
        val actions = mutableListOf<HomeScreenAction>()
        override fun onAction(action: HomeScreenAction) { actions += action }
        override fun onPlaybackAction(action: PlaybackAction) {}
    }
    private var received: PlayerEditorSession? = null
    private val screens = object : RecorderScreens() {
        @Composable override fun Home(showRecordsScreen: () -> Unit, showSettingsScreen: () -> Unit,
            showRecordInfoScreen: (Long) -> Unit, showLostRecordsScreen: (Record) -> Unit,
            uiState: HomeScreenState, event: SharedFlow<HomeScreenEvent?>, onAction: (HomeScreenAction) -> Unit,
            showAudioEditorScreen: (PlayerEditorSession) -> Unit,
            initialTranscriptInteraction: TranscriptInteractionSnapshot,
            onTranscriptState: (Long, TranscriptInteractionSnapshot) -> Unit) {
            Column {
                Text("home")
                Button(onClick = { showAudioEditorScreen(session) }) { Text("edit home") }
                Button(onClick = { onTranscriptState(7, text); showRecordsScreen() }) { Text("library") }
            }
        }
        @Composable override fun Records(onPopBackStack: () -> Unit, showRecordInfoScreen: (Long) -> Unit,
            showDeletedRecordsScreen: () -> Unit, showLostRecordsScreen: (List<Record>) -> Unit,
            playerState: PlayerUiState, onPlayerAction: (PlaybackAction) -> Unit,
            showAudioEditorScreen: (Long, String, Long, Long) -> Unit) {
            Column {
                Text("records")
                Button(onClick = { showAudioEditorScreen(7, session.path, 2400, 6000) }) { Text("edit library") }
                Button(onClick = { onPopBackStack(); onPopBackStack() }) { Text("back twice") }
            }
        }
        @Composable override fun Editor(onBack: (Long) -> Unit, onSaved: () -> Unit, initialSession: PlayerEditorSession?,
            onSettings: () -> Unit) {
            SideEffect { received = initialSession }
            var draft by rememberSaveable { mutableStateOf("unchanged draft") }
            Column {
                Text("editor")
                Text(draft)
                Button(onClick = { draft = "unsaved draft" }) { Text("change draft") }
                Button(onClick = { onBack(3200); onBack(3200) }) { Text("return twice") }
                Button(onClick = { onSaved(); onSaved() }) { Text("save twice") }
            }
        }
    }
    private fun content(): @Composable () -> Unit = {
        AppTheme(darkTheme = false) {
            RecorderNavigationGraph(rememberCoroutineScope(), home, false, screens = screens)
        }
    }
    @Test fun homeEditorRestorationPreservesSessionAndBackIsConsumedOnce() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent(content())
        compose.onNodeWithText("edit home").performClick()
        compose.onNodeWithText("editor").assertExists()
        compose.runOnIdle { assertEquals(session, received) }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("editor").assertExists()
        compose.runOnIdle { assertEquals(session, received) }
        compose.onNodeWithText("return twice").performClick()
        compose.onNodeWithText("home").assertExists()
        compose.runOnIdle { assertEquals(1, home.actions.filterIsInstance<HomeScreenAction.SeekToTime>().size) }
    }
    @Test fun libraryEditorKeepsSharedPlayerContextAndConsumesSaveOnce() {
        compose.setContent(content())
        compose.onNodeWithText("library").performClick()
        compose.onNodeWithText("edit library").performClick()
        compose.onNodeWithText("editor").assertExists()
        compose.runOnIdle { assertEquals(session, received) }
        compose.onNodeWithText("save twice").performClick()
        compose.onNodeWithText("records").assertExists()
        compose.runOnIdle { assertEquals(1, home.actions.count { it == HomeScreenAction.ReloadEditedRecord }) }
        compose.onNodeWithText("back twice").performClick()
        compose.onNodeWithText("home").assertExists()
    }
    @Test fun launcherRecordingNavigationKeepsTheEditorAndItsUnsavedDraftInTheBackStack() {
        val prefs = mockk<PrefsV2>(relaxed = true) {
            every { isFirstRun } returns false
            every { startRecordingOnLaunch } returns true
            every { settingAudioSource } returns AudioSource.MIC
        }
        val launches = AppLaunchViewModel(SavedStateHandle(), prefs, RecordingOwnership())
        compose.setContent {
            AppTheme(darkTheme = false) {
                RecorderNavigationGraph(rememberCoroutineScope(), home, false, screens = screens, launchRequests = launches)
            }
        }
        compose.onNodeWithText("edit home").performClick()
        compose.onNodeWithText("change draft").performClick()
        compose.onNodeWithText("unsaved draft").assertExists()
        compose.runOnIdle { launches.accept(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)) }
        compose.onNodeWithText("home").assertExists()
        Espresso.pressBack()
        compose.onNodeWithText("editor").assertExists()
        compose.onNodeWithText("unsaved draft").assertExists()
    }

}
