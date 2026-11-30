package com.dimowner.audiorecorder.v2.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.records.*
import com.dimowner.audiorecorder.v2.data.model.SortOrder
import com.dimowner.audiorecorder.v2.theme.AppTheme
import com.dimowner.audiorecorder.v2.transcription.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic UI only; duration scale belongs to the test composition, never system settings. */
class UiMotionTest {
    private val motion = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }
    @get:Rule val compose = createComposeRule(effectContext = motion)
    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun rapidHeaderChangesLeaveOneActiveSearchFieldWithItsQuery() {
        val mode = mutableStateOf(RecordsHeaderMode.BROWSE)
        val query = mutableStateOf("")
        compose.setContent { AppTheme(darkTheme = false) {
            RecordsHeaderTransition(mode.value) { shown, active ->
                when (shown) {
                    RecordsHeaderMode.BROWSE -> ScrollableRecordsTopBar(label(R.string.records), SortOrder.DateDesc, 0,
                        {}, {}, {}, { mode.value = RecordsHeaderMode.SEARCH }, TopAppBarDefaults.pinnedScrollBehavior())
                    RecordsHeaderMode.SEARCH -> RecordsSearchTopBar(query.value, { query.value = it },
                        { mode.value = RecordsHeaderMode.BROWSE }, active)
                    RecordsHeaderMode.SELECTION -> MultiSelectTopBar(2, { mode.value = RecordsHeaderMode.BROWSE }, {}, {}, {})
                }
            }
        } }
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(label(R.string.search)).performClick()
        compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
        compose.onNode(hasSetTextAction()).assertIsFocused().performTextInput("memo")
        compose.runOnIdle { mode.value = RecordsHeaderMode.SELECTION }
        compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.runOnIdle { mode.value = RecordsHeaderMode.SEARCH }
        compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(1)
        compose.onNode(hasSetTextAction()).assertIsFocused().assertTextEquals("memo").performTextReplacement("memo 2")
        compose.mainClock.advanceTimeBy(3000)
        compose.runOnIdle { assertEquals("memo 2", query.value) }
    }

    @Test fun transcriptCollapseRespectsSlowAndDisabledMotion() {
        val expanded = mutableStateOf(true)
        val vm = FakeRecognition().apply { text = "A synthetic transcript with enough words for a reading panel." }
        compose.setContent { AppTheme(darkTheme = false) {
            Column { ExpandableTranscriptPanel(expanded.value, 7, "fixture", vm, Modifier.testTag("transcriptPanel")) }
        } }
        compose.onNodeWithText(vm.text).assertExists()
        val fullHeight = compose.onNodeWithTag("transcriptPanel").fetchSemanticsNode().size.height
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { motion.scaleFactor = 2f; expanded.value = false }
        compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(80)
        val duringHeight = compose.onNodeWithTag("transcriptPanel").fetchSemanticsNode().size.height
        assertTrue("Panel should shrink over intermediate frames", duringHeight in 1 until fullHeight)
        compose.mainClock.advanceTimeBy(4000)
        compose.onNodeWithText(vm.text).assertDoesNotExist()
        compose.runOnIdle { expanded.value = true }
        compose.mainClock.advanceTimeBy(4000)
        compose.onNodeWithText(vm.text).assertExists()
        compose.runOnIdle { motion.scaleFactor = 0f; expanded.value = false }
        compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(vm.text).assertDoesNotExist()
    }

    @Test fun recognitionCrossfadeAlwaysUsesTheCurrentActionAndSingleAccessibleLabel() {
        val status = mutableStateOf<TranscriptStatus?>(null)
        val expanded = mutableStateOf(false)
        val actions = mutableListOf<String>()
        compose.setContent { AppTheme(darkTheme = false) {
            TranscriptionRecordAction(status.value, true, { actions += "read"; expanded.value = !expanded.value },
                { actions += "start" }, { actions += "cancel" }, expanded.value)
        } }
        compose.onNodeWithContentDescription(label(R.string.transcription_recognize)).performClick()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { status.value = TranscriptStatus(7, Transcript.RUNNING, "auto", 12, "", "", 1) }
        compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
        compose.onAllNodesWithContentDescription(label(R.string.transcription_recognize)).assertCountEquals(0)
        compose.onNodeWithContentDescription(label(R.string.transcription_cancel)).performClick()
        compose.runOnIdle { status.value = status.value!!.copy(state = Transcript.DONE) }
        compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription(label(R.string.transcription_read)).performClick()
        compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription(label(R.string.transcription_collapse)).performClick()
        compose.mainClock.advanceTimeBy(3000)
        compose.runOnIdle { assertEquals(listOf("start", "cancel", "read", "read"), actions) }
    }
}
