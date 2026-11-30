package com.dimowner.audiorecorder.v2.app

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.test.platform.app.InstrumentationRegistry
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.components.*
import com.dimowner.audiorecorder.v2.editing.AudioSegment
import com.dimowner.audiorecorder.v2.theme.AppTheme
import com.dimowner.audiorecorder.v2.transcription.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic Compose sessions: never reads/deletes real recordings or clears application data. */
class BookmarksUiTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun label(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun initial(marks: List<AudioBookmark>) = TimelineWaveformState(10000, 10000, 5000, 0f,
        3000, 7000, null, listOf(AudioSegment(0, 10000)), bookmarks = marks)
    private fun wave() = compose.onNodeWithContentDescription(label(R.string.editor_waveform))
    private fun handle(state: TimelineWaveformState, kind: MarkerKind): MarkerHandle {
        val size = wave().fetchSemanticsNode().size
        val span = waveformViewportDuration(state.duration, state.zoomLevel)
        val left = state.position - span / 2
        return markerHandles(bookmarkMarkers(state.bookmarks, state.position.toDouble(), span, size.width.toFloat(),
            42 * context.resources.displayMetrics.density), size.width.toFloat(), size.height.toFloat(), context.resources.displayMetrics.density,
            state.start?.let { ((it - left) / span * size.width).toFloat() }, state.end?.let { ((it - left) / span * size.width).toFloat() })
            .first { it.kind == kind }
    }
    private fun center(rect: MarkerRect) = Offset((rect.left + rect.right) / 2, (rect.top + rect.bottom) / 2)

    @Test fun aCenterDragScrubsInsteadOfMovingTheNearbyABLine() {
        val original = initial(emptyList()); var boundaries = 0; var seeks = 0
        compose.setContent { AppTheme(darkTheme = false) {
            TimelineWaveform(original, true, androidx.compose.ui.unit.Dp(200f), { seeks++ }, { boundaries++ }, { boundaries++ }, { _, _ -> })
        } }
        val flag = handle(original, MarkerKind.START)
        wave().performTouchInput { swipe(Offset(flag.x, height / 2f), Offset(flag.x + 100, height / 2f), 300) }
        compose.runOnIdle { assertTrue(seeks > 0); assertEquals(0, boundaries) }
    }
    @Test fun bookmarkDragSnapsAndCommitsExactlyOnce() {
        val mark = AudioBookmark("drag", 4500, "keep me"); val original = initial(listOf(mark))
        val moves = mutableListOf<Pair<AudioBookmark, Long>>(); var paused = 0
        compose.setContent { AppTheme(darkTheme = false) {
            TimelineWaveform(original, true, androidx.compose.ui.unit.Dp(200f), {}, {}, {}, { _, _ -> },
                onBookmarkMove = { b, t, finished -> moves += b to t; finished() }, onBookmarkDragStart = { paused++ })
        } }
        val point = center(handle(original, MarkerKind.BOOKMARK).rect)
        wave().performTouchInput { down(point); moveTo(point + Offset(40f, 0f), 100); moveTo(point + Offset(50f, 0f), 100); up() }
        compose.runOnIdle { assertEquals(listOf(mark to 5000L), moves); assertEquals(1, paused) }
    }
    @Test fun cancelledBookmarkDragNeverWrites() {
        val original = initial(listOf(AudioBookmark("cancel", 4500))); var moves = 0
        compose.setContent { AppTheme(darkTheme = true) {
            TimelineWaveform(original, true, androidx.compose.ui.unit.Dp(200f), {}, {}, {}, { _, _ -> }, onBookmarkMove = { _, _, finished -> moves++; finished() })
        } }
        val point = center(handle(original, MarkerKind.BOOKMARK).rect)
        wave().performTouchInput { down(point); moveTo(point + Offset(100f, 0f), 100); cancel() }
        compose.runOnIdle { assertEquals(0, moves) }
    }
    @Test fun holdingAFlagDoesNotOpenEditorOrSelection() {
        val original = initial(listOf(AudioBookmark("hold", 4500))); var actions = 0
        compose.setContent { AppTheme(darkTheme = true) {
            TimelineWaveform(original, true, androidx.compose.ui.unit.Dp(200f), {}, {}, {}, { _, _ -> }, onBookmark = { _, _ -> actions++ })
        } }
        val point = center(handle(original, MarkerKind.BOOKMARK).rect)
        wave().performTouchInput { longClick(point, 900) }
        compose.runOnIdle { assertEquals(0, actions) }
    }
    @Test fun pinchCancelsAPendingBookmarkMove() {
        val original = initial(listOf(AudioBookmark("pinch", 4500))); var moves = 0; var zooms = 0
        compose.setContent { AppTheme(darkTheme = false) {
            TimelineWaveform(original, true, androidx.compose.ui.unit.Dp(200f), {}, {}, {}, { _, _ -> zooms++ }, onBookmarkMove = { _, _, finished -> moves++; finished() })
        } }
        val point = center(handle(original, MarkerKind.BOOKMARK).rect)
        wave().performTouchInput {
            down(0, point); moveTo(0, point + Offset(80f, 0f), 100)
            down(1, point + Offset(180f, 100f)); moveTo(1, point + Offset(240f, 100f), 100); up(1); up(0)
        }
        compose.runOnIdle { assertEquals(0, moves); assertTrue(zooms > 0) }
    }
    @Test fun denseGroupReportsOnlyItsMembersAndCanBeChosenIndividually() {
        val marks = List(1000) { AudioBookmark("dense-$it", 5000, "same instant") }
        val original = initial(marks); var members = emptyList<AudioBookmark>()
        compose.setContent { AppTheme(darkTheme = false) {
            TimelineWaveform(original, true, androidx.compose.ui.unit.Dp(200f), {}, {}, {}, { _, _ -> }, onBookmarkGroup = { members = it })
        } }
        val point = center(handle(original, MarkerKind.BOOKMARK).rect)
        wave().performTouchInput { click(point) }
        compose.runOnIdle { assertEquals(marks.map { it.id }.toSet(), members.map { it.id }.toSet()) }
    }

    @Test fun aGroupedTagKeepsEveryLineAtItsOwnTime() {
        val marks = listOf(AudioBookmark("line-one", 4400), AudioBookmark("line-two", 4600))
        val state = mutableStateOf(initial(emptyList()))
        compose.setContent { AppTheme(darkTheme = false) {
            TimelineWaveform(state.value, true, androidx.compose.ui.unit.Dp(200f), {}, {}, {}, { _, _ -> })
        } }
        val baseline = wave().captureToImage().toPixelMap()
        compose.runOnIdle { state.value = initial(marks) }
        val rendered = wave().captureToImage().toPixelMap()
        val span = waveformViewportDuration(state.value.duration, state.value.zoomLevel)
        val left = state.value.position - span / 2
        val group = bookmarkMarkers(marks, state.value.position.toDouble(), span, rendered.width.toFloat(),
            42 * context.resources.displayMetrics.density).single()
        assertEquals(2, group.bookmarks.size)
        val y = rendered.height / 2
        fun changedNear(at: Float) = (-2..2).any { delta ->
            val x = (at.toInt() + delta).coerceIn(0, rendered.width - 1)
            baseline[x, y] != rendered[x, y]
        }
        marks.forEach { assertTrue("Missing line at ${it.timeMs}", changedNear(((it.timeMs - left) / span * rendered.width).toFloat())) }
        assertFalse("The group must not replace member lines with its midpoint", changedNear(group.x))
    }

    private val marks = listOf(AudioBookmark("one", 1000, "first description"), AudioBookmark("two", 2000, "second description"), AudioBookmark("three", 3000, "leave this"))
    @Test fun longPressOnListTextSelectsAndBatchDeleteOnlyRemovesChosenIds() {
        val state = mutableStateOf(BookmarksState(1, marks, ready = true)); var changed = emptySet<String>()
        compose.setContent { AppTheme(darkTheme = false) {
            val ui = remember { BookmarkUiState(initialList = true) }
            BookmarkDialogs(ui, state.value, 10000, 0, {}, {}, {}, { _, done -> done() },
                onBatch = { batch, done -> changed = batch.deleteIds; state.value = state.value.copy(bookmarks = batch.applyTo(state.value.bookmarks)); done() },
                onAutomatic = {}, onConfirmAutomatic = {}, onDismissAutomatic = {})
        } }
        compose.onNodeWithText("first description").performTouchInput { longClick() }
        compose.onNodeWithText(label(R.string.bookmarks_selected, 1)).assertExists()
        compose.onNodeWithText("first description").assertIsSelected()
        compose.onNodeWithText("second description").performClick()
        compose.onNodeWithText(label(R.string.bookmarks_selected, 2)).assertExists()
        listOf(R.string.bookmarks_select_all, R.string.bookmarks_clear_selection, R.string.delete, R.string.bookmarks_manual).forEach {
            compose.onNodeWithContentDescription(label(it)).assertExists()
            compose.onAllNodesWithText(label(it)).assertCountEquals(0)
        }
        compose.onNodeWithContentDescription(label(R.string.delete)).performClick()
        compose.onNodeWithText(label(R.string.bookmarks_delete_confirm, 2)).assertExists()
        compose.onAllNodesWithText(label(R.string.delete)).onLast().performClick()
        compose.runOnIdle { assertEquals(setOf("one", "two"), changed); assertEquals(listOf(marks[2]), state.value.bookmarks) }
    }
    @Test fun listSelectionSurvivesStateRestoration() {
        val restoration = StateRestorationTester(compose); var reference: BookmarkUiState? = null
        restoration.setContent { AppTheme(darkTheme = false) {
            val ui = rememberBookmarkUiState("session"); reference = ui
            LaunchedEffect(Unit) { ui.listOpen = true }
            BookmarkDialogs(ui, BookmarksState(1, marks, ready = true), 10000, 0, {}, {}, {}, { _, _ -> }, { _, _ -> }, {}, {}, {})
        } }
        compose.onNodeWithText("first description").performTouchInput { longClick() }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(setOf("one"), reference!!.selectedIds); assertTrue(reference!!.listOpen) }
    }
    @Test fun automaticOverwriteNeedsConfirmationAndScopesTheSelection() {
        val state = mutableStateOf(BookmarksState(1, marks, ready = true)); var confirmed = 0; var scope = emptySet<String>()
        compose.setContent { AppTheme(darkTheme = false) {
            val ui = remember { BookmarkUiState(initialList = true) }
            BookmarkDialogs(ui, state.value, 10000, 0, {}, {}, {}, { _, _ -> }, { _, _ -> },
                onAutomatic = { ids -> scope = ids; state.value = state.value.copy(automaticPlan = BookmarkBatch(marks.take(1), comments = mapOf("one" to "new text"))) },
                onConfirmAutomatic = { confirmed++; state.value = state.value.copy(automaticPlan = null) }, onDismissAutomatic = { state.value = state.value.copy(automaticPlan = null) })
        } }
        compose.onNodeWithText("first description").performTouchInput { longClick() }
        compose.onNodeWithContentDescription(label(R.string.bookmarks_update)).performClick()
        compose.onNodeWithText(context.resources.getQuantityString(R.plurals.bookmarks_replace_confirm, 1, 1)).assertExists()
        compose.runOnIdle { assertEquals(0, confirmed); assertEquals(setOf("one"), scope) }
        compose.onAllNodesWithText(label(R.string.bookmarks_update)).onLast().performClick()
        compose.runOnIdle { assertEquals(1, confirmed) }
    }
    @Test fun automaticDescriptionsUseAnIconAndLongPressOnlyShowsItsTooltip() {
        var scope = emptySet<String>()
        compose.setContent { AppTheme(darkTheme = false) {
            val ui = remember { BookmarkUiState(initialList = true) }
            BookmarkDialogs(ui, BookmarksState(1, marks, ready = true), 10000, 0, {}, {}, {}, { _, _ -> }, { _, _ -> },
                onAutomatic = { scope = it }, onConfirmAutomatic = {}, onDismissAutomatic = {})
        } }
        val label = label(R.string.bookmarks_auto)
        compose.onAllNodesWithText(label).assertCountEquals(0)
        compose.onNodeWithContentDescription(label).performTouchInput { longClick() }
        compose.onNodeWithText(label).assertIsDisplayed()
        compose.runOnIdle { assertTrue(scope.isEmpty()) }
        compose.onNodeWithContentDescription(label).performClick()
        compose.runOnIdle { assertEquals(marks.map { it.id }.toSet(), scope) }
    }
    @Test fun decorativeDividersPreserveWordLongPressAndText() {
        var selected = -1
        compose.setContent { AppTheme(darkTheme = false) {
            TimedTextTrack(listOf(TranscriptWord("Первое", 0, 500), TranscriptWord("слово", 500, 1000)),
                500, false, 1f, null, {}, onWordLongPress = { selected = it },
                bookmarks = listOf(AudioBookmark("divider", 500), AudioBookmark("trailing", 1000)))
        } }
        compose.onNodeWithText("слово").performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(1, selected) }
        compose.onAllNodesWithText("|").assertCountEquals(0)
    }
}
