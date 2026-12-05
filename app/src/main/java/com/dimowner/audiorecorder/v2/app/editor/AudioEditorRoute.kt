package com.dimowner.audiorecorder.v2.app.editor

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dimowner.audiorecorder.v2.transcription.TranscriptionViewModel
import com.dimowner.audiorecorder.v2.transcription.*
import com.dimowner.audiorecorder.v2.editing.AudioEditAction
import com.dimowner.audiorecorder.v2.editing.AudioEditOutput
import com.dimowner.audiorecorder.v2.editing.canCopyPackets
import com.dimowner.audiorecorder.v2.editing.AudioSegments
import com.dimowner.audiorecorder.v2.editing.sourcePosition
import com.dimowner.audiorecorder.v2.editing.AudioEditFeedback
import com.dimowner.audiorecorder.v2.editing.AudioEditViewModel

private val frameAlignedFormats = setOf("m4a", "mp4", "3gp", "3gpp", "aac", "amr", "awb")

@Composable
internal fun AudioEditorRoute(onBack: (Long) -> Unit, onSaved: () -> Unit, initialSession: PlayerEditorSession? = null,
    onSettings: () -> Unit) {
    com.dimowner.audiorecorder.v2.data.export.FragmentShareFeedback()
    val vm: AudioEditorViewModel = hiltViewModel()
    remember(vm, initialSession) { vm.seedSession(initialSession); true }
    val edits: AudioEditViewModel = hiltViewModel()
    val transcription: TranscriptionViewModel = hiltViewModel()
    val bookmarks: BookmarksViewModel = hiltViewModel()
    LaunchedEffect(vm.state.record?.id, vm.state.record?.path) { vm.state.record?.let { bookmarks.load(it.id) } }
    val sourceBookmarks = bookmarks.state.takeIf { it.recordId == vm.state.record?.id } ?: BookmarksState()
    val workingBookmarks = remember(sourceBookmarks.bookmarks, vm.state.draft?.segments) {
        vm.state.draft?.segments?.let { sourceBookmarks.bookmarks.onTimeline(it) }.orEmpty()
    }
    val workingCaptions = remember(sourceBookmarks.captions, vm.state.draft?.segments) {
        val index = sourceBookmarks.captions
        val segments = vm.state.draft?.segments
        if (index == null || segments == null) null else BookmarkCaptionIndex(
            SearchableTranscript(index.words.joinToString(" ") { it.text }, index.words).onTimeline(segments).timedWords)
    }
    fun applyBookmarkBatch(batch: BookmarkBatch, done: () -> Unit) {
        val segments = vm.state.draft?.segments ?: return
        try { bookmarks.apply(batch.toSourceBookmarks(sourceBookmarks.bookmarks, segments), done) }
        catch (_: BookmarkAmbiguousException) { bookmarks.reportAmbiguous() }
        catch (_: BookmarkChangedException) { bookmarks.reportConflict() }
    }
    val editState by edits.status.state.collectAsStateWithLifecycle()
    var transcribeAfterSave by rememberSaveable { mutableStateOf(false) }
    var output by rememberSaveable { mutableStateOf(AudioEditOutput.AUTO) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    var hasOriginal by remember(vm.state.record?.path) { mutableStateOf(false) }
    LaunchedEffect(vm.state.record?.path, editState.revision) {
        vm.state.record?.path?.let { hasOriginal = edits.hasOriginal(it) }
    }
    AudioEditFeedback { vm.stopPreview() }
    LaunchedEffect(editState.revision, editState.busy, editState.error, lifecycleState) {
        if (lifecycleState == Lifecycle.State.RESUMED && edits.takeCompletedResult()) {
            onSaved()
        }
    }
    fun start(at: Long, action: AudioEditAction, end: Long?, names: List<String>? = null, sourceStart: Long = 0, segments: String? = null) {
        val source = vm.state.source ?: return
        if (editState.busy || vm.state.isRenaming) return
        edits.start(source, at, action, end, names, sourceStart, segments, transcribeAfterSave, output,
            prepare = vm::prepareSave)
    }
    AudioEditorScreen(state = vm.state, busy = editState.busy || vm.state.isRenaming, hasOriginal = hasOriginal,
        onBack = { onBack(vm.state.draft?.segments?.sourcePosition(vm.state.position) ?: vm.state.position) }, onSeek = vm::seek, onStart = vm::setStart, onEnd = vm::setEnd,
        onViewport = vm::viewport, onPreview = vm::preview, onStop = vm::stop,
        onShareFragment = { vm.shareSelection(false) }, onShareText = { vm.shareSelection(true) }, onSettings = onSettings,
        onRename = { if (!editState.busy) vm.rename(it) }, onUndo = vm::undo,
        onRedo = vm::redo, onDeleteSelection = vm::applyDelete, onGain = vm::applyLevel,
        onTrim = vm::applyTrim, onPreviewTrim = vm::previewTrim, onPreviewDelete = vm::previewDelete, onTap = vm::tapBoundary,
        onAutoGain = vm::autoGain, onAnalyzePauses = vm::analyzePauses,
        onPreviewPauseCuts = vm::previewPauseCuts, onApplyPauseCuts = vm::applyPauseCuts,
        onCloseAnalysis = vm::closeAnalysis,
        onCheckGain = vm::checkLevel, onPreviewGain = vm::previewLevel, onCloseGain = vm::closeGain,
        onStopPreview = vm::stopPreview, onLoop = vm::toggleLoop, onAction = vm::selectAction,
        onDismissError = vm::dismissError, onSpeed = vm::speed,
        onSplitPoint = { vm.stopPreview(); vm.state.position },
        onSplit = vm::stageSplit, onSelectionGestureStart = vm::beginSelectionGesture,
        onSelectionGestureEnd = vm::finishSelectionGesture, onCancelRestore = vm::cancelRestore,
        onOutput = { output = it }, onTranscribe = { transcribeAfterSave = it }, transcription = transcription,
        onPause = vm::pause, onSelectRange = vm::setSelection, onResetRange = vm::resetSelection,
        bookmarkState = sourceBookmarks.copy(bookmarks = workingBookmarks, captions = workingCaptions),
        onBookmarkCreate = { bookmark, done ->
            try { vm.state.draft?.segments?.let { bookmarks.create(bookmark.copy(timeMs = uniqueBookmarkSourceTime(it, bookmark.timeMs)), done) } }
            catch (_: BookmarkAmbiguousException) { bookmarks.reportAmbiguous() }
        },
        onBookmarkBatch = ::applyBookmarkBatch,
        onBookmarkMove = { bookmark, at, finished ->
            val segments = vm.state.draft?.segments
            if (segments == null) finished() else try {
                val batch = BookmarkBatch(listOf(bookmark), times = mapOf(bookmark.id to at)).toSourceBookmarks(sourceBookmarks.bookmarks, segments)
                bookmarks.moveBatch(batch, finished)
            } catch (_: BookmarkAmbiguousException) { bookmarks.reportAmbiguous(); finished()
            } catch (_: BookmarkChangedException) { bookmarks.reportConflict(); finished() }
        },
        onBookmarkAutomatic = { bookmarks.prepareAutomatic(it, vm.state.draft?.segments) },
        onBookmarkConfirmAutomatic = { bookmarks.state.automaticPlan?.let { bookmarks.apply(it) { } } },
        onBookmarkDismissAutomatic = bookmarks::dismissAutomatic,
        onBookmarkRetry = { vm.state.record?.let { bookmarks.load(it.id) } },
        onSave = {
            vm.state.draft?.takeIf { it.canSave }?.let { start(if (it.action == AudioEditAction.SPLIT) requireNotNull(it.splitPosition) else 0,
                it.action, it.selection.duration, it.splitNames?.map { name ->
                    val extension = when (output) {
                        AudioEditOutput.WAV -> "wav"
                        AudioEditOutput.ORIGINAL -> vm.state.exportProfile?.extension ?: vm.state.record!!.format
                        AudioEditOutput.AUTO -> if (it.segments.canCopyPackets && vm.state.record!!.format.lowercase() in frameAlignedFormats && vm.state.exportProfile?.packetSilence == true)
                            vm.state.exportProfile?.extension ?: splitOutputExtension(vm.state.record!!.format) else name.substringAfterLast('.')
                    }
                    name.substringBeforeLast('.') + "." + extension
                }, 0,
                if (it.action == AudioEditAction.RESTORE) null else it.encodedSegments) }
        })
}

