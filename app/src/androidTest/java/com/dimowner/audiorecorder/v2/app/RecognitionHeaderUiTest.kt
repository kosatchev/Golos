package com.dimowner.audiorecorder.v2.app

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.components.WaveformState
import com.dimowner.audiorecorder.v2.app.editor.*
import com.dimowner.audiorecorder.v2.app.home.*
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.theme.AppTheme
import com.dimowner.audiorecorder.v2.transcription.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RecognitionHeaderUiTest {
    @get:Rule val compose = createComposeRule()
    private val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and
        SemanticsMatcher.keyNotDefined(SemanticsActions.SetProgress)
    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
    private fun status(id: Long, value: Int = 37, state: String = Transcript.RUNNING, phase: String = "recognizing") =
        TranscriptStatus(id, state, "auto", value, "", "", 1, phase)
    private fun assertProgress(value: Float) {
        val node = compose.onNode(progress)
        assertEquals(value, node.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0.001f)
        // Material3 deliberately expands accessibility bounds; the painted layout stays 2 dp.
        compose.onNodeWithTag("record-transcription-progress").assertHeightIsEqualTo(2.dp)
    }
    @Test fun currentFileUsesTheSameThinStripWithoutVisiblePercentageOrText() {
        compose.setContent { AppTheme(darkTheme = false) { CurrentRecordTranscriptionProgress(7, status(7)) } }
        assertProgress(0.37f)
        compose.onAllNodes(hasText("%", substring = true)).assertCountEquals(0)
        compose.onAllNodes(hasText("37", substring = true)).assertCountEquals(0)
    }
    @Test fun anotherFilesProgressAndFinishedJobsDoNotShowAHeaderStrip() {
        val row = mutableStateOf<TranscriptStatus?>(status(8))
        compose.setContent { AppTheme(darkTheme = true) { CurrentRecordTranscriptionProgress(7, row.value) } }
        compose.onAllNodes(progress).assertCountEquals(0)
        compose.runOnIdle { row.value = status(7, 100, Transcript.DONE) }
        compose.onAllNodes(progress).assertCountEquals(0)
    }
    @Test fun changingTheCurrentFileCannotLeakThePreviousFilesOrBatchProgress() {
        val vm = FakeRecognition(); vm.statuses.getOrPut(7) { MutableStateFlow(null) }.value = status(7)
        val id = mutableLongStateOf(7)
        compose.setContent { AppTheme(darkTheme = false) {
            CurrentRecordTranscriptionProgress(id.longValue, rememberRecordTranscriptionStatus(id.longValue, vm))
        } }
        assertProgress(0.37f)
        compose.runOnIdle { id.longValue = 8 }
        compose.onAllNodes(progress).assertCountEquals(0)
        compose.runOnIdle { vm.statuses.getValue(8).value = status(8, 63) }
        assertProgress(0.63f)
    }
    @Test fun thePlayerMenuQueuesItsCurrentFile() {
        val vm = FakeRecognition()
        compose.setContent { AppTheme(darkTheme = false) {
            HomeScreen({}, {}, {}, {}, HomeScreenState(recordId = 7, recordPath = "/synthetic.wav", recordName = "fixture",
                isShowWaveform = true, isShowLoadingProgress = false, waveformState = WaveformState(durationMills = 10000)),
                MutableSharedFlow(), {}, transcription = vm)
        } }
        compose.onNodeWithContentDescription(label(R.string.golos_dropdown_menu)).performClick()
        compose.onNodeWithText(label(R.string.transcription_recognize)).performClick()
        compose.runOnIdle { assertEquals(listOf(7L to false), vm.starts); vm.statuses.getValue(7).value = status(7) }
        assertProgress(0.37f)
        capture("bookmarks-player-current.png")
    }
    @Test fun theEditorMenuQueuesTheSourceRecordingAndShowsItsProgress() {
        val vm = FakeRecognition()
        compose.setContent { AppTheme(darkTheme = true) { EditorFixture(vm) } }
        compose.onNodeWithContentDescription(label(R.string.editor_tools)).performClick()
        compose.onNodeWithText(label(R.string.transcription_recognize)).performClick()
        compose.runOnIdle { assertEquals(listOf(7L to false), vm.starts); vm.statuses.getValue(7).value = status(7, 62) }
        assertProgress(0.62f)
        capture("bookmarks-editor-current.png")
    }
    @Test fun rerunningRecognitionRequiresConfirmationBeforeReplacingTheCurrentText() {
        val vm = FakeRecognition(); vm.statuses[7] = MutableStateFlow(status(7, 100, Transcript.DONE))
        compose.setContent { AppTheme(darkTheme = false) { EditorFixture(vm) } }
        compose.onNodeWithContentDescription(label(R.string.editor_tools)).performClick()
        compose.onNodeWithText(label(R.string.transcription_recognize_again)).performClick()
        compose.onNodeWithText(label(R.string.transcription_recognize_again_help)).assertExists()
        compose.runOnIdle { assertTrue(vm.starts.isEmpty()) }
        compose.onNodeWithText(label(R.string.transcription_recognize)).performClick()
        compose.runOnIdle { assertEquals(listOf(7L to true), vm.starts) }
    }
    private fun capture(name: String) {
        val bitmap = compose.onRoot().captureToImage()
        val path = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, name)
        path.outputStream().use { bitmap.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    @Composable private fun EditorFixture(vm: TranscriptionPresentation) {
        val record = RecordEntity(id = 7, name = "Fixture", duration = 10000, created = 0, added = 0, removed = Long.MAX_VALUE,
            path = "/synthetic.wav", format = "wav", size = 1000, sampleRate = 16000, channelCount = 1, bitrate = 16000,
            isBookmarked = false, isWaveformProcessed = true, isMovedToRecycle = false, amps = intArrayOf(1, 2))
        AudioEditorScreen(AudioEditorState(record = record, draft = EditorDraft(EditorSelection(10000)), position = 4000, loading = false),
            false, false, onBack = {}, onSeek = {}, onStart = {}, onEnd = {}, onViewport = { _, _ -> }, onStop = {}, onRename = {},
            onUndo = {}, onPreview = {}, onStopPreview = {}, onLoop = {}, onAction = {}, onDismissError = {}, onSave = {},
            onSplitPoint = { 0L }, onSplit = { _, _ -> }, transcription = vm,
            bookmarkState = BookmarksState(7, listOf(AudioBookmark("preview-1", 2000, "sample"),
                AudioBookmark("preview-2", 4000, "sample"), AudioBookmark("preview-3", 7500, "sample")), ready = true))
    }
}

internal class FakeRecognition : TranscriptionPresentation {
    var text = ""
    val statuses = mutableMapOf<Long, MutableStateFlow<TranscriptStatus?>>()
    val starts = mutableListOf<Pair<Long, Boolean>>()
    override val overview = MutableStateFlow(SpeechOverview(0.99f, active = true))
    override val error = ""
    override val fileReplacement: TranscriptFileReplacement? = null
    override fun observeStatus(id: Long) = statuses.getOrPut(id) { MutableStateFlow(null) }
    override fun observeTranscript(id: Long) = MutableStateFlow<Transcript?>(null)
    override suspend fun read(id: Long) = text
    override suspend fun readTimed(id: Long): TimedTranscript? = null
    override fun start(id: Long, force: Boolean) { starts += id to force }
    override fun deleteText(id: Long) {}
    override fun cancel(id: Long) {}
    override fun cancelAll() {}
    override fun retryFile(id: Long, replaceExisting: String?) {}
    override fun dismissFileReplacement() {}
    override fun replaceFile() {}
    override fun keepExistingFile() {}
    override fun dismissError() {}
    override fun exportDiagnostics(context: Context) {}
    override fun export(context: Context, id: Long, name: String) {}
    override fun saveText(id: Long, uri: Uri) {}
}
