package com.dimowner.audiorecorder.v2.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.records.RecordsFilterTouchPanel
import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilter
import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilterOptions
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic controls only: no permissions, recordings, preferences, or system settings. */
open class RecordsFilterPanelUiTest {
    @get:Rule val compose = createComposeRule()
    private val filter = mutableStateOf(RecordsFilter(bookmarkedOnly = true))
    private val visible = mutableStateOf(true)
    private var dismissed = 0
    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
    private fun bitrate() = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.value_kbps, 128)
    private fun content(height: Dp) {
        compose.setContent { MaterialTheme {
            Box(Modifier.requiredSize(360.dp, height)) {
                RecordsFilterTouchPanel(visible.value, filter.value, RecordsFilterOptions(
                    formats = listOf("wav", "m4a", "aac", "mp3"),
                    sampleRates = listOf(8000, 16000, 22050, 32000, 44100, 48000),
                    channelCounts = listOf(1, 2), bitrates = listOf(48000, 96000, 128000, 192000)),
                    onFilterChange = { filter.value = it }, onClear = { filter.value = RecordsFilter() },
                    onDismiss = { dismissed++; visible.value = false })
            }
        } }
    }

    @Test fun aShortWindowCanScrollToSelectAndClearTheBottomFilter() {
        content(300.dp)
        compose.onNodeWithText(bitrate()).assertExists().performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(setOf(128000), filter.value.bitrates); assertEquals(0, dismissed) }
        compose.onNodeWithText(label(R.string.filter)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.clear)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(filter.value.isEmpty); assertEquals(0, dismissed) }
        compose.onNodeWithContentDescription(label(R.string.filter_dismiss)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test fun scrollingTheOptionsDoesNotDismissButDraggingTheHandleDoes() {
        content(300.dp)
        compose.onNode(hasScrollAction()).performTouchInput { swipeUp() }
        compose.runOnIdle { assertEquals(0, dismissed) }
        compose.onNodeWithText(bitrate()).performScrollTo().assertIsDisplayed()
        val body = compose.onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        // The grab bar follows the scroll body: 6 dp padding plus half its 4 dp height.
        compose.onRoot().performTouchInput {
            down(Offset(body.center.x, body.bottom + 8f * density))
            moveBy(Offset(0f, -180f * density), 400)
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test fun aTallWindowDisplaysTheBottomFilterWithoutScrolling() {
        content(660.dp)
        compose.onNodeWithText(bitrate()).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(setOf(128000), filter.value.bitrates) }
    }
}
