package com.dimowner.audiorecorder.v2.app

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.test.platform.app.InstrumentationRegistry
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.components.WaveformState
import com.dimowner.audiorecorder.v2.app.home.*
import com.dimowner.audiorecorder.v2.theme.AppTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Synthetic presentation only: no real recordings, storage mutations or microphone access. */
class HomeConfirmationUiTest {
    @get:Rule val compose = createComposeRule()
    private val actions = mutableListOf<HomeScreenAction>()
    private val events = MutableSharedFlow<HomeScreenEvent?>()
    private val visible = mutableStateOf(fixture(7))
    private fun fixture(id: Long) = HomeScreenState(recordId = id, recordName = "fixture-$id",
        recordPath = "/synthetic-$id.wav", recordFormat = "wav", isShowWaveform = true,
        isShowLoadingProgress = false, isShowImportProgress = true,
        waveformState = WaveformState(durationMills = 10_000, waveformData = intArrayOf(10, 40, 10)))
    private fun text(id: Int, vararg args: Any) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)
    private fun content(state: MutableState<HomeScreenState> = visible) {
        compose.setContent { AppTheme(darkTheme = false) {
            HomeScreen({}, {}, {}, {}, state.value, events, { actions += it }, canSaveAs = true)
        } }
    }
    private fun open(menuText: Int) {
        compose.onNodeWithContentDescription(text(R.string.golos_dropdown_menu)).performClick()
        if (menuText in listOf(R.string.rename, R.string.save_as, R.string.delete, R.string.file_flag_add, R.string.file_flag_remove))
            compose.onNodeWithText(text(R.string.player_menu_record)).performScrollTo().performClick()
        compose.onNodeWithText(text(menuText)).performScrollTo().performClick()
    }
    private fun importedSelection() { compose.runOnIdle { visible.value = fixture(8).copy(isShowImportProgress = false) } }

    @Test fun deleteConfirmationKeepsTheDisplayedNameAndIdWhenImportCompletes() {
        content(); open(R.string.delete)
        importedSelection()
        compose.onNodeWithText(text(R.string.move_record_to_trash, "fixture-7")).assertExists()
        compose.onNodeWithText(text(R.string.btn_yes)).performClick()
        compose.runOnIdle { assertEquals(7L, actions.filterIsInstance<HomeScreenAction.DeleteRecord>().single().recordId) }
    }

    @Test fun renameKeepsTheEnteredNameAndOriginalIdWhenImportCompletes() {
        content(); open(R.string.rename)
        compose.onNode(hasSetTextAction()).performTextReplacement("my new name")
        importedSelection()
        compose.onNode(hasSetTextAction()).assertTextEquals("my new name")
        compose.onNodeWithText(text(R.string.btn_save)).performClick()
        compose.runOnIdle {
            assertEquals(HomeScreenAction.RenameRecord(7, "my new name"), actions.filterIsInstance<HomeScreenAction.RenameRecord>().single())
        }
    }

    @Test fun exportConfirmationKeepsTheOriginalIdWhenImportCompletes() {
        content(); open(R.string.save_as)
        importedSelection()
        compose.onNodeWithText(text(R.string.record_name_will_be_copied_into_downloads, "fixture-7")).assertExists()
        compose.onNodeWithText(text(R.string.btn_yes)).performClick()
        compose.runOnIdle { assertEquals(7L, actions.filterIsInstance<HomeScreenAction.SaveRecordAs>().single().recordId) }
    }

    @Test fun anOpenConfirmationRestoresItsOriginalTarget() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { AppTheme(darkTheme = false) {
            HomeScreen({}, {}, {}, {}, visible.value, events, { actions += it }, canSaveAs = true)
        } }
        open(R.string.delete)
        restoration.emulateSavedInstanceStateRestore()
        importedSelection()
        compose.onNodeWithText(text(R.string.move_record_to_trash, "fixture-7")).assertExists()
        compose.onNodeWithText(text(R.string.btn_yes)).performClick()
        compose.runOnIdle { assertEquals(7L, actions.filterIsInstance<HomeScreenAction.DeleteRecord>().single().recordId) }
    }
}
