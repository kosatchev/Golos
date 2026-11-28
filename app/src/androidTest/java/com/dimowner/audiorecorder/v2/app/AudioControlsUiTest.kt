package com.dimowner.audiorecorder.v2.app

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.components.PlaybackControls
import com.dimowner.audiorecorder.v2.app.home.BottomBar
import com.dimowner.audiorecorder.v2.app.home.BottomBarState
import com.dimowner.audiorecorder.v2.data.model.PlaybackSpeed
import com.dimowner.audiorecorder.v2.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Real controls with a deterministic session; never starts a recorder or edits user data. */
class AudioControlsUiTest {
    @get:Rule val compose = createComposeRule()
    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    @Test fun recordingControlsDispatchStartPauseResumeAndStop() {
        val state = mutableStateOf(BottomBarState.READY_TO_START_RECORDING)
        val commands = mutableListOf<String>()
        compose.setContent {
            AppTheme(darkTheme = false) {
                BottomBar({}, {},
                    { commands += "start"; state.value = BottomBarState.RECORDING },
                    { commands += "pause"; state.value = BottomBarState.PAUSED },
                    { commands += "resume"; state.value = BottomBarState.RECORDING },
                    { commands += "stop"; state.value = BottomBarState.READY_TO_START_RECORDING },
                    {}, state.value)
            }
        }
        compose.onNodeWithText(label(R.string.button_record)).performClick()
        compose.onNodeWithText(label(R.string.button_pause)).performClick()
        compose.onNodeWithText(label(R.string.button_resume)).performClick()
        compose.onNodeWithContentDescription(label(R.string.button_stop)).performClick()
        compose.onNodeWithText(label(R.string.button_record)).assertExists()
        compose.runOnIdle { assertEquals(listOf("start", "pause", "resume", "stop"), commands) }
    }

    @Test fun pausedRecordingHasAnExplicitDiscardAction() {
        var discarded = 0
        compose.setContent {
            AppTheme(darkTheme = true) {
                BottomBar({}, {}, {}, {}, {}, {}, { discarded++ }, BottomBarState.PAUSED)
            }
        }
        compose.onNodeWithText(label(R.string.delete)).performClick()
        compose.runOnIdle { assertEquals(1, discarded) }
    }

    @Test fun playbackRepeatExposesCheckedStateAndStopDispatchesIndependently() {
        val repeat = mutableStateOf(false)
        var stopped = 0
        compose.setContent {
            AppTheme(darkTheme = false) {
                PlaybackControls(false, repeat.value, PlaybackSpeed.NORMAL, {}, { stopped++ },
                    { repeat.value = !repeat.value }, {})
            }
        }
        compose.onNodeWithContentDescription(label(R.string.editor_loop)).assertIsOff().performClick()
        compose.onNodeWithContentDescription(label(R.string.editor_loop)).assertIsOn()
        compose.onNodeWithContentDescription(label(R.string.editor_stop)).performClick()
        compose.runOnIdle { assertEquals(1, stopped); assertEquals(true, repeat.value) }
    }
}
