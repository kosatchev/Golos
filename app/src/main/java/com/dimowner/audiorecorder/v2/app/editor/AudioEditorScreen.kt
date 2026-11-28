package com.dimowner.audiorecorder.v2.app.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.RenameAlertDialog
import com.dimowner.audiorecorder.v2.app.components.CachedWaveform
import com.dimowner.audiorecorder.v2.app.components.MAX_CONTENT_WIDTH_WIDE
import com.dimowner.audiorecorder.v2.app.components.rememberWindowLayout
import com.dimowner.audiorecorder.v2.app.home.TimePanel
import com.dimowner.audiorecorder.v2.app.home.EditablePlaybackTime
import com.dimowner.audiorecorder.v2.app.toInfoCombinedText
import com.dimowner.audiorecorder.v2.data.toRecord
import com.dimowner.audiorecorder.util.TimeUtils
import com.dimowner.audiorecorder.v2.audio.PlaybackInterval
import com.dimowner.audiorecorder.v2.transcription.PlaybackTranscriptTrack
import com.dimowner.audiorecorder.v2.transcription.TranscriptionViewModel
import com.dimowner.audiorecorder.v2.transcription.*
import com.dimowner.audiorecorder.v2.app.home.formatPlaybackPosition
import com.dimowner.audiorecorder.v2.app.home.parsePlaybackPosition
import com.dimowner.audiorecorder.v2.data.model.PlaybackSpeed
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.editing.AudioEditAction
import com.dimowner.audiorecorder.v2.editing.AudioEditOutput
import com.dimowner.audiorecorder.v2.editing.canCopyPackets
import com.dimowner.audiorecorder.v2.editing.LevelChange
import com.dimowner.audiorecorder.v2.editing.JoinTransition
import com.dimowner.audiorecorder.v2.editing.CutTransitions
import com.dimowner.audiorecorder.v2.editing.AudioSegments
import com.dimowner.audiorecorder.v2.editing.needsPcm
import com.dimowner.audiorecorder.v2.editing.sourcePosition
import com.dimowner.audiorecorder.v2.editing.AudioEditFeedback
import com.dimowner.audiorecorder.v2.editing.AudioEditViewModel
import com.dimowner.audiorecorder.v2.theme.AppTheme
import kotlinx.coroutines.launch

private val frameAlignedFormats = setOf("m4a", "mp4", "3gp", "3gpp", "aac", "amr", "awb")

@Composable
internal fun AudioEditorRoute(onBack: (Long) -> Unit, onSaved: () -> Unit, initialSession: PlayerEditorSession? = null) {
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
    val editState by edits.status.state.collectAsState()
    val scope = rememberCoroutineScope()
    var transcribeAfterSave by rememberSaveable { mutableStateOf(false) }
    var output by rememberSaveable { mutableStateOf(AudioEditOutput.AUTO) }
    var starting by remember { mutableStateOf(false) }
    var savedResult by rememberSaveable { mutableStateOf(false) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    var hasOriginal by remember(vm.state.record?.path) { mutableStateOf(false) }
    LaunchedEffect(vm.state.record?.path, editState.revision) {
        vm.state.record?.path?.let { hasOriginal = edits.hasOriginal(it) }
    }
    AudioEditFeedback { vm.stopPreview(); savedResult = true }
    LaunchedEffect(savedResult, lifecycleState) {
        if (savedResult && lifecycleState == Lifecycle.State.RESUMED) {
            savedResult = false
            onSaved()
        }
    }
    fun start(at: Long, action: AudioEditAction, end: Long?, names: List<String>? = null, sourceStart: Long = 0, segments: String? = null) {
        val record = vm.state.record ?: return
        if (editState.busy || starting || vm.state.isRenaming) return
        starting = true
        scope.launch {
            try {
                vm.prepareSave()
                edits.start(record.path, at, action, end, names, sourceStart, segments, transcribeAfterSave, output)
            } finally { starting = false }
        }
    }
    AudioEditorScreen(state = vm.state, busy = editState.busy || starting || vm.state.isRenaming, hasOriginal = hasOriginal,
        onBack = { onBack(vm.state.draft?.segments?.sourcePosition(vm.state.position) ?: vm.state.position) }, onSeek = vm::seek, onStart = vm::setStart, onEnd = vm::setEnd,
        onViewport = vm::viewport, onPreview = vm::preview, onStop = vm::stop,
        onRename = { if (!editState.busy && !starting) vm.rename(it) }, onUndo = vm::undo,
        onRedo = vm::redo, onDeleteSelection = vm::applyDelete, onGain = vm::applyLevel,
        onTrim = vm::applyTrim, onPreviewTrim = vm::previewTrim, onPreviewDelete = vm::previewDelete, onTap = vm::tapBoundary,
        onCheckGain = vm::checkLevel, onPreviewGain = vm::previewLevel, onCloseGain = vm::closeGain,
        onStopPreview = vm::stopPreview, onLoop = vm::toggleLoop, onAction = vm::selectAction,
        onDismissError = vm::dismissError, onSpeed = vm::speed,
        onSplitPoint = { vm.stopPreview(); vm.state.position },
        onSplit = vm::stageSplit, onSelectionGestureStart = vm::beginSelectionGesture,
        onSelectionGestureEnd = vm::finishSelectionGesture, onCancelRestore = vm::cancelRestore,
        onOutput = { output = it }, onTranscribe = { transcribeAfterSave = it }, transcription = transcription,
        onPause = vm::pause, onSelectRange = vm::setSelection, onResetRange = vm::resetSelection,
        bookmarkState = sourceBookmarks.copy(bookmarks = workingBookmarks), onBookmarkSave = { bookmark, done ->
            val previous = workingBookmarks.firstOrNull { it.id == bookmark.id }
            val sourceTime = if (previous?.timeMs == bookmark.timeMs) sourceBookmarks.bookmarks.first { it.id == bookmark.id }.timeMs
                else vm.state.draft?.segments?.let { bookmarkSourceTime(it, bookmark.timeMs) } ?: bookmark.timeMs
            bookmarks.save(bookmark.copy(timeMs = sourceTime), done)
        }, onBookmarkDelete = bookmarks::delete, onBookmarkRetry = { vm.state.record?.let { bookmarks.load(it.id) } },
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
                if (it.action == AudioEditAction.RESTORE) null else AudioSegments.encode(it.segments)) }
        })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioEditorScreen(state: AudioEditorState, busy: Boolean, hasOriginal: Boolean,
    onBack: () -> Unit, onSeek: (Long) -> Unit, onStart: (Long) -> Unit, onEnd: (Long) -> Unit,
    onViewport: (Long, Float) -> Unit, onStop: () -> Unit, onRename: (String) -> Unit,
    onUndo: () -> Unit, onPreview: () -> Unit, onStopPreview: () -> Unit,
    onLoop: () -> Unit, onAction: (AudioEditAction) -> Unit, onDismissError: () -> Unit, onSave: () -> Unit,
    onSplitPoint: () -> Long, onSplit: (Long, List<String>) -> Unit,
    onRedo: () -> Unit = {}, onDeleteSelection: (JoinTransition) -> Unit = {}, onGain: (LevelChange) -> Unit = {},
    onCheckGain: (LevelChange) -> Unit = {}, onPreviewGain: (LevelChange) -> Unit = {}, onCloseGain: () -> Unit = {},
    onTrim: (CutTransitions) -> Unit = {}, onPreviewTrim: (CutTransitions) -> Unit = {},
    onPreviewDelete: (JoinTransition) -> Unit = {}, onTap: (Long, Boolean) -> Unit = { _, _ -> },
    onSelectionGestureStart: () -> Unit = {}, onSelectionGestureEnd: () -> Unit = {}, onCancelRestore: () -> Unit = {}, onSpeed: (PlaybackSpeed) -> Unit = {}, onTranscribe: (Boolean) -> Unit = {},
    transcription: TranscriptionViewModel? = null, onPause: () -> Unit = onStopPreview,
    onSelectRange: (Long, Long) -> Unit = { _, _ -> }, onResetRange: () -> Unit = {},
    bookmarkState: BookmarksState = BookmarksState(), onBookmarkSave: (AudioBookmark, () -> Unit) -> Unit = { _, _ -> },
    onBookmarkDelete: (AudioBookmark, () -> Unit) -> Unit = { _, _ -> }, onBookmarkRetry: () -> Unit = {},
    onOutput: (AudioEditOutput) -> Unit = {}) {
    val draft = state.draft
    val record = state.record
    val duration = state.duration
    val context = LocalContext.current
    val bookmarkUi = rememberBookmarkUiState(record?.id ?: -1L)
    val transcriptInteraction = com.dimowner.audiorecorder.v2.transcription.rememberTranscriptInteractionState(record?.id ?: -1L, state.initialTranscriptInteraction)
    if (record != null && duration > 0) BookmarkDialogs(bookmarkUi, bookmarkState.copy(busy = bookmarkState.busy || busy),
        duration, state.position, onSeek, onPause, onBookmarkSave, onBookmarkDelete, onBookmarkRetry)
    val openBookmark: (AudioBookmark?, Boolean) -> Unit = { bookmark, edit ->
        onPause()
        if (bookmark == null) bookmarkUi.listOpen = true
        else if (edit) bookmarkUi.edit(bookmark) else onSeek(bookmark.timeMs)
    }
    val recordInfo = remember(record, context) { record?.toRecord()?.toInfoCombinedText(context).orEmpty() }
    var showDiscard by rememberSaveable { mutableStateOf(false) }
    var showSave by rememberSaveable { mutableStateOf(false) }
    var transcribe by rememberSaveable(showSave) { mutableStateOf(false) }
    var timeTarget by rememberSaveable { mutableIntStateOf(0) }
    var cutDialog by rememberSaveable { mutableIntStateOf(0) }
    var showGain by rememberSaveable { mutableStateOf(false) }
    var showRename by rememberSaveable { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var splitPosition by rememberSaveable { mutableLongStateOf(-1L) }
    val stopPreview by rememberUpdatedState(onStopPreview)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) stopPreview()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stopPreview() }
    }
    val leave: () -> Unit = {
        onStopPreview()
        if (draft?.canSave == true) showDiscard = true else onBack()
    }
    val dismissSave: () -> Unit = {
        showSave = false
        if (draft?.action == AudioEditAction.RESTORE) onCancelRestore()
    }
    BackHandler(enabled = !busy, onBack = leave)
    BackHandler(enabled = busy) { }
    val compact = rememberWindowLayout().isCompactHeight
    Scaffold(contentWindowInsets = WindowInsets.safeDrawing, topBar = {
        TopAppBar(title = { Text(stringResource(R.string.edit_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = leave, enabled = !busy) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.editor_cancel))
            } }, actions = {
                EditorIconAction(stringResource(R.string.editor_reset_changes), !busy && state.canUndo,
                    onUndo) { Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.editor_reset_changes)) }
                EditorIconAction(stringResource(R.string.editor_redo), !busy && state.canRedo,
                    onRedo) { Icon(Icons.AutoMirrored.Filled.Redo, stringResource(R.string.editor_redo)) }
                Spacer(Modifier.width(24.dp))
                EditorIconAction(stringResource(R.string.editor_save), !busy && draft?.canSave == true,
                    { onStopPreview(); showSave = true }) { Icon(Icons.Default.Save, stringResource(R.string.editor_save)) }
                Box {
                    IconButton(onClick = { showMenu = true }, enabled = !busy) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.editor_tools))
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.bookmarks_add)) }, enabled = !busy && bookmarkState.ready,
                            leadingIcon = { Icon(painterResource(R.drawable.ic_bookmark_add), null) },
                            onClick = { showMenu = false; val at = state.position; onPause(); bookmarkUi.add(at) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.bookmarks_title)) }, enabled = !busy,
                            leadingIcon = { Icon(painterResource(R.drawable.ic_bookmark_list), null) },
                            onClick = { showMenu = false; onPause(); bookmarkUi.listOpen = true })
                        DropdownMenuItem(text = { Text(stringResource(R.string.player_reset_ab)) },
                            enabled = !busy && draft?.selection?.hasMarkers == true,
                            leadingIcon = { Icon(painterResource(R.drawable.ic_reset_ab), null) },
                            onClick = { showMenu = false; onResetRange() })
                        if (hasOriginal) DropdownMenuItem(text = { Text(stringResource(R.string.edit_restore)) },
                            enabled = !busy,
                            leadingIcon = { Icon(Icons.Default.Restore, null) },
                            onClick = { showMenu = false; onAction(AudioEditAction.RESTORE); showSave = true })
                    }
                }
            })
    }) { padding ->
        if (state.loading) Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        else if (record != null && draft != null) Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = MAX_CONTENT_WIDTH_WIDE).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy || state.waveformLoading || state.previewPreparing) LinearProgressIndicator(Modifier.fillMaxWidth())
                val waveformState = if (splitPosition >= 0) state.copy(draft = draft.copy(selection = EditorSelection(duration), action = AudioEditAction.KEEP_RANGE)) else state
                EditorWaveform(waveformState, !busy, if (compact) 160.dp else 200.dp, onSeek, onStart, onEnd, onViewport, onSelectionGestureStart, onSelectionGestureEnd, onTap,
                    if (bookmarkState.ready) bookmarkState.bookmarks else emptyList(), openBookmark)
                PlaybackTranscriptTrack(record.id, record.path, transcription, state.position,
                    state.isPlaying, state.playbackSpeed.value,
                    PlaybackInterval(record.path, duration, draft.selection.a, draft.selection.b, state.loop),
                    onSeek = onSeek, onSeekStart = onPause, onSeekProgress = onSeek, onSeekEnd = onSeek,
                    onPause = onPause, onSelectRange = onSelectRange, timelineSegments = draft.segments,
                    enabled = !busy, selectionResetKey = state.wordSelectionRevision, interactionState = transcriptInteraction)
                EditorControlGrid(state, !busy, onPreview, onStop, onLoop, onSpeed,
                    { action -> if (action == AudioEditAction.KEEP_RANGE) { onStopPreview(); cutDialog = 1 } else onAction(action) },
                    { onStopPreview(); cutDialog = 2 }, { onStopPreview(); showGain = true }) { splitPosition = onSplitPoint() }
                draft.splitNames?.let { Text(stringResource(R.string.editor_split_save, it[0], it[1]), style = MaterialTheme.typography.bodySmall) }
                Text(stringResource(R.string.editor_selection_duration, formatPlaybackPosition(if (draft.selection.hasMarkers) draft.selection.length else 0, duration >= 3_600_000)),
                    Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BoundaryButton(Modifier.weight(1f), stringResource(R.string.editor_start), draft.selection.a,
                        duration, !busy) { onPause(); timeTarget = 1 }
                    BoundaryButton(Modifier.weight(1f), stringResource(R.string.editor_end), draft.selection.b,
                        duration, !busy) { onPause(); timeTarget = 2 }
                }
                TimePanel(recordName = record.name, recordDescription = "", recordInfo = recordInfo,
                    recordDuration = formatPlaybackPosition(state.position, duration >= 3_600_000),
                    timeStart = TimeUtils.formatTimeIntervalHourMinSec2(0),
                    timeEnd = TimeUtils.formatTimeIntervalHourMinSec2(duration),
                    progress = (state.position.toDouble() / duration).toFloat(),
                    isSliderEnabled = !busy, isRenameAvailable = !busy,
                    onRenameClick = { onPause(); showRename = true }, onDescriptionClick = {},
                    onProgressChange = { onSeek((it * duration).toLong()) },
                    counter = {
                        EditablePlaybackTime(state.position, duration, !busy,
                            source = "${record.id}:${record.path}:$duration", onSeek = onSeek,
                            onEditingChanged = { if (it) onPause() }, textScale = 2f / 3f)
                    })
            }
        } else Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.editor_load_failed), textAlign = TextAlign.Center)
        }
    }
    if (showRename && record != null) RenameAlertDialog(record.name,
        onAcceptClick = { showRename = false; onRename(it) }, onDismissClick = { showRename = false })
    if (timeTarget != 0 && draft != null) BoundaryTimeDialog(timeTarget, draft.selection, state.position,
        onDismiss = { timeTarget = 0 }, onConfirm = {
            if (timeTarget == 1) onStart(it) else onEnd(it)
            timeTarget = 0
        })
    if (splitPosition >= 0 && record != null) SplitAudioDialog(record.copy(duration = duration, format = if (draft?.segments?.needsPcm == true && !(draft.segments.canCopyPackets && state.exportProfile?.packetSilence == true && record.format.lowercase() in frameAlignedFormats)) "wav" else record.format), splitPosition,
        onDismiss = { splitPosition = -1 }, onConfirm = { names ->
            val at = splitPosition
            splitPosition = -1
            onSplit(at, names)
        })
    if (showGain) GainDialog(state, onCheckGain, onPreviewGain,
        onDismiss = { onCloseGain(); showGain = false },
        onApply = { onCloseGain(); onGain(it); showGain = false })
    if (cutDialog != 0 && draft != null) CutDialog(state, cutDialog == 2,
        onDismiss = { onStopPreview(); cutDialog = 0 },
        onPreviewTrim = onPreviewTrim, onPreviewDelete = onPreviewDelete,
        onTrim = { onStopPreview(); onTrim(it); cutDialog = 0 },
        onDelete = { onStopPreview(); onDeleteSelection(it); cutDialog = 0 })
    if (showDiscard) AlertDialog(onDismissRequest = { showDiscard = false },
        title = { Text(stringResource(R.string.editor_discard_title)) }, text = { Text(stringResource(R.string.editor_discard_help)) },
        confirmButton = { TextButton(onClick = { showDiscard = false; onBack() }) { Text(stringResource(R.string.editor_discard)) } },
        dismissButton = { TextButton(onClick = { showDiscard = false }) { Text(stringResource(R.string.editor_continue)) } })
    val packetExport = draft?.segments?.canCopyPackets == true && record?.format?.lowercase() in frameAlignedFormats &&
        state.exportProfile?.packetSilence == true
    val processingExport = draft != null && (draft.segments.needsPcm && !packetExport ||
        record?.format?.lowercase() !in frameAlignedFormats + "wav")
    var saveOriginal by rememberSaveable(record?.id) { mutableStateOf(false) }
    val originalAvailable = state.exportProfile != null
    val saveExtension = when {
        processingExport && saveOriginal && originalAvailable -> state.exportProfile!!.extension
        processingExport -> "wav"
        packetExport -> state.exportProfile!!.extension
        else -> splitOutputExtension(record?.format ?: "wav")
    }
    val savedSplitNames = draft?.splitNames?.map { it.substringBeforeLast('.') + "." + saveExtension }
    if (showSave && draft != null && record != null) AlertDialog(onDismissRequest = dismissSave,
        title = { Text(stringResource(if (draft.action == AudioEditAction.RESTORE) R.string.edit_restore else R.string.editor_save)) }, text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (draft.action == AudioEditAction.SPLIT) stringResource(R.string.editor_split_save, savedSplitNames!![0], savedSplitNames[1])
                else if (draft.action == AudioEditAction.RESTORE) stringResource(R.string.edit_restore_help)
                else stringResource(R.string.editor_save_working, formatPlaybackPosition(duration, duration >= 3_600_000)))
            if (processingExport && draft.action != AudioEditAction.RESTORE) {
                Text(stringResource(R.string.editor_pcm_output), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { saveOriginal = false }) {
                    RadioButton(!saveOriginal || !originalAvailable, { saveOriginal = false })
                    Text(stringResource(R.string.editor_output_wav))
                }
                if (record.format.lowercase() != "wav") {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable(enabled = originalAvailable) { saveOriginal = true }) {
                        RadioButton(saveOriginal && originalAvailable, { saveOriginal = true }, enabled = originalAvailable)
                        Text(stringResource(R.string.editor_output_original, record.format.uppercase()))
                    }
                    if (!originalAvailable) Text(stringResource(R.string.editor_encoder_unavailable), style = MaterialTheme.typography.bodySmall)
                }
            } else if (record.format.lowercase() in frameAlignedFormats && draft.action != AudioEditAction.RESTORE)
                Text(stringResource(R.string.editor_frame_precision), style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = transcribe, onCheckedChange = { transcribe = it })
                Text(stringResource(R.string.transcribe_on_save), Modifier.clickable { transcribe = !transcribe })
            }
        } }, confirmButton = { TextButton(onClick = { onOutput(if (processingExport) {
            if (saveOriginal && originalAvailable) AudioEditOutput.ORIGINAL else AudioEditOutput.WAV
        } else AudioEditOutput.AUTO); onTranscribe(transcribe); showSave = false; onSave() }) {
            Text(stringResource(if (draft.action == AudioEditAction.RESTORE) R.string.edit_restore else R.string.editor_save))
        } }, dismissButton = { TextButton(onClick = dismissSave) { Text(stringResource(R.string.editor_cancel)) } })
    if (state.error.isNotEmpty()) AlertDialog(onDismissRequest = onDismissError, text = { Text(state.error) },
        confirmButton = { TextButton(onClick = onDismissError) { Text(stringResource(R.string.library_done)) } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorTooltip(label: String, content: @Composable () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState(), content = content)
}

@Composable
private fun EditorIconAction(label: String, enabled: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit) {
    EditorTooltip(label) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) { icon() }
    }
}

@Composable
private fun EditorControlGrid(state: AudioEditorState, enabled: Boolean, onPreview: () -> Unit, onStop: () -> Unit,
    onLoop: () -> Unit, onSpeed: (PlaybackSpeed) -> Unit, onAction: (AudioEditAction) -> Unit, onDelete: () -> Unit, onGain: () -> Unit, onSplit: () -> Unit) {
    val at = state.position
    val duration = state.duration
    Column {
        com.dimowner.audiorecorder.v2.app.components.PlaybackControls(
            modifier = Modifier.fillMaxWidth(), isPlaying = state.isPlaying || state.previewPreparing,
            repeat = state.loop, speed = state.playbackSpeed, enabled = enabled,
            onPlayPause = onPreview, onStop = onStop, onRepeat = onLoop, onSpeed = onSpeed)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(3f)) {
                Box(Modifier.weight(1f).height(52.dp), contentAlignment = Alignment.Center) {
                    val label = stringResource(R.string.editor_delete_selection)
                    EditorIconAction(label, enabled && state.draft?.selection?.length != duration, onDelete) {
                        Icon(Icons.Default.Delete, label)
                    }
                }
                Box(Modifier.weight(1f).height(52.dp), contentAlignment = Alignment.Center) {
                    val label = stringResource(R.string.editor_keep_selection)
                    EditorIconAction(label, enabled && state.draft?.selection?.isTrimmed == true, { onAction(AudioEditAction.KEEP_RANGE) }) {
                        Icon(Icons.Default.Crop, label)
                    }
                }
                Box(Modifier.weight(1f).height(52.dp), contentAlignment = Alignment.Center) {
                    val label = stringResource(R.string.editor_gain)
                    EditorIconAction(label, enabled, onGain) { Icon(Icons.Default.VolumeUp, label) }
                }
            }
            Spacer(Modifier.width(12.dp))
            Box(Modifier.weight(1f).height(52.dp), contentAlignment = Alignment.Center) {
                EditorIconAction(stringResource(R.string.edit_split), enabled && at in 1 until duration, onSplit) {
                    Icon(Icons.Default.ContentCut, stringResource(R.string.edit_split))
                }
            }
        }
    }
}

@Composable
private fun BoundaryButton(modifier: Modifier, label: String, value: Long?, duration: Long, enabled: Boolean, onTime: () -> Unit) {
    OutlinedButton(onClick = onTime, enabled = enabled, modifier = modifier) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(value?.let { formatPlaybackPosition(it, duration >= 3_600_000) } ?: "—", fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
private fun BoundaryTimeDialog(target: Int, selection: EditorSelection, position: Long, onDismiss: () -> Unit, onConfirm: (Long) -> Unit) {
    var text by rememberSaveable(target) { mutableStateOf(formatPlaybackPosition(if (target == 1) selection.start else selection.end,
        selection.duration >= 3_600_000)) }
    fun valid(time: Long) = if (target == 1) time in 0 until selection.end else time in selection.start + 1..selection.duration
    val parsed = parsePlaybackPosition(text, selection.duration)?.takeIf(::valid)
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(if (target == 1) R.string.editor_start else R.string.editor_end)) },
        text = { Column {
            OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true,
                label = { Text(stringResource(R.string.editor_time_format)) }, isError = parsed == null,
                supportingText = { if (parsed == null) Text(stringResource(R.string.editor_range_invalid)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { parsed?.let(onConfirm) }))
            TextButton(enabled = valid(position), onClick = { text = formatPlaybackPosition(position, selection.duration >= 3_600_000) }) {
                Text(stringResource(R.string.editor_set_here) + " · " + formatPlaybackPosition(position, selection.duration >= 3_600_000))
            }
        } }, confirmButton = { TextButton(onClick = { parsed?.let(onConfirm) }, enabled = parsed != null) { Text(stringResource(R.string.library_done)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.editor_cancel)) } })
}

@Composable
private fun SplitAudioDialog(record: RecordEntity, at: Long, onDismiss: () -> Unit, onConfirm: (List<String>) -> Unit) {
    val extension = splitOutputExtension(record.format)
    val proposed = proposedSplitNames(record.name, extension)
    var first by rememberSaveable(record.id, at) { mutableStateOf(proposed[0]) }
    var second by rememberSaveable(record.id, at) { mutableStateOf(proposed[1]) }
    val names = listOf(first.trim(), second.trim())
    val valid = validSplitNames(names, extension) && at in 1 until record.duration
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.editor_split_title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.editor_split_draft_help))
            Text(stringResource(R.string.editor_split_at, formatPlaybackPosition(at, record.duration >= 3_600_000)))
            OutlinedTextField(first, { first = it }, singleLine = true, label = { Text(stringResource(R.string.editor_split_first)) })
            Text(stringResource(R.string.editor_split_part, formatPlaybackPosition(0), formatPlaybackPosition(at), formatPlaybackPosition(at)),
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(second, { second = it }, singleLine = true, label = { Text(stringResource(R.string.editor_split_second)) })
            Text(stringResource(R.string.editor_split_part, formatPlaybackPosition(at), formatPlaybackPosition(record.duration),
                formatPlaybackPosition(record.duration - at)), style = MaterialTheme.typography.bodySmall)
            if (!valid) Text(stringResource(R.string.editor_split_names_invalid, extension), color = MaterialTheme.colorScheme.error)
            if (record.format.lowercase() in frameAlignedFormats) Text(stringResource(R.string.editor_frame_precision), style = MaterialTheme.typography.bodySmall)
        } }, confirmButton = { TextButton(onClick = { onConfirm(names) }, enabled = valid) { Text(stringResource(R.string.editor_apply_split)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.editor_cancel)) } })
}

@Preview(showBackground = true, locale = "ru", widthDp = 390, heightDp = 1000)
@Composable
private fun AudioEditorPreview() {
    val duration = 18_000L
    val amps = remember { IntArray(1000) { (kotlin.math.abs(kotlin.math.sin(it * 0.17)) * 22000).toInt() } }
    val waveform = remember { CachedWaveform(amps) }
    AppTheme {
        AudioEditorScreen(AudioEditorState(record = RecordEntity(name = "Встреча", duration = duration, created = 0,
            added = 0, removed = Long.MAX_VALUE, path = "preview.wav", format = "wav", size = 0, sampleRate = 44100,
            channelCount = 1, bitrate = 0, isBookmarked = false, isWaveformProcessed = true, isMovedToRecycle = false,
            amps = amps), waveform = waveform, draft = EditorDraft(EditorSelection(duration, 2500, 15000)), position = 7000, loading = false),
            busy = false, hasOriginal = true, onBack = {}, onSeek = {}, onStart = {}, onEnd = {}, onViewport = { _, _ -> },
            onStop = {}, onRename = {}, onUndo = {}, onPreview = {}, onStopPreview = {}, onLoop = {}, onAction = {},
            onDismissError = {}, onSave = {}, onSplitPoint = { 7000 }, onSplit = { _, _ -> })
    }
}
