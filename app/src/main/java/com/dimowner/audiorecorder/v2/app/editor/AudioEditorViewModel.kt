package com.dimowner.audiorecorder.v2.app.editor

import androidx.core.net.toUri
import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.components.CachedWaveform
import com.dimowner.audiorecorder.v2.data.model.PlaybackSpeed
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.di.qualifiers.IoDispatcher
import com.dimowner.audiorecorder.v2.editing.*
import com.dimowner.audiorecorder.v2.app.adjustWaveformHeights
import com.dimowner.audiorecorder.v2.library.LibraryPaths
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import com.dimowner.audiorecorder.v2.library.SafStorage
import com.dimowner.audiorecorder.v2.transcription.onTimeline
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PauseCutPlan(val before: EditorDraft, val after: EditorDraft, val cuts: List<PauseRange>) {
    val removedMs get() = before.selection.duration - after.selection.duration
}

data class AudioEditorState(
    val record: RecordEntity? = null,
    val draft: EditorDraft? = null,
    val position: Long = 0,
    val zoomLevel: Float = 0f,
    val loop: Boolean = false,
    val playbackSpeed: PlaybackSpeed = PlaybackSpeed.NORMAL,
    val isPlaying: Boolean = false,
    val loading: Boolean = true,
    val error: String = "",
    val waveform: CachedWaveform? = null,
    val waveformLoading: Boolean = false,
    val isRenaming: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val previewPreparing: Boolean = false,
    val gainClipping: Boolean? = null,
    val gainChecking: Boolean = false,
    val gainCheckFailed: Boolean = false,
    val analyzing: Boolean = false,
    val analysisError: String = "",
    val autoGainDb: Float = 0f,
    val autoGainRevision: Int = 0,
    val pausePlan: PauseCutPlan? = null,
    val wordSelectionRevision: Int = 0,
    val exportProfile: AudioExportProfile? = null,
    val initialTranscriptInteraction: com.dimowner.audiorecorder.v2.transcription.TranscriptInteractionSnapshot = com.dimowner.audiorecorder.v2.transcription.TranscriptInteractionSnapshot(),
    val source: AudioEditSource? = null,
) {
    val duration: Long get() = draft?.selection?.duration ?: record?.duration ?: 0L
}

@HiltViewModel
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class AudioEditorViewModel @Inject constructor(
    application: Application,
    private val saved: SavedStateHandle,
    private val database: AppDatabase,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val playerFactory: EditorPlayerFactory,
    private val library: LibraryRepository,
    private val operations: com.dimowner.audiorecorder.v2.data.RecordOperations,
) : AndroidViewModel(application) {
    var state by mutableStateOf(AudioEditorState(
        position = (saved.get<Long>("cursor") ?: saved.get<Long>("position") ?: 0).coerceAtLeast(0),
        loop = saved.get<Boolean>("loop") ?: false,
        playbackSpeed = saved.get<String>("speed")?.let { runCatching { PlaybackSpeed.valueOf(it) }.getOrNull() }
            ?: PlaybackSpeed.NORMAL))
        private set
    @Inject lateinit var fragments: com.dimowner.audiorecorder.v2.data.export.FragmentSharing
    fun shareSelection(textOnly: Boolean) {
        val draft = state.draft ?: return
        val source = state.source ?: return
        if (!draft.selection.hasMarkers) return
        fragments.request(com.dimowner.audiorecorder.v2.data.export.FragmentShareRequest(source,
            draft.selection.start, draft.selection.end, draft.encodedSegments, textOnly))
    }

    private var player: ExoPlayer? = null
    private var previewStart = 0L
    private var activePreviewSelection: EditorSelection? = null
    private var auditionPreview = false
    private var auditionResume = 0L
    private var auditionSegments: List<AudioSegment>? = null
    private var progressJob: Job? = null
    private var waveformJob: Job? = null
    private var previewJob: Job? = null
    private var previewGeneration = 0
    private var gainJob: Job? = null
    private var analysisJob: Job? = null
    private var analysisGeneration = 0
    private val previewCache = EditorPreviewCache(application)
    private val future = mutableListOf<EditorSnapshot>()
    private val history = mutableListOf<EditorSnapshot>()
    private var gesture: EditorSnapshot? = null
    private var beforeRestore: EditorDraft? = null

    init {
        viewModelScope.launch {
            try {
                val path = requireNotNull(saved.get<String>("path"))
                val hintedSession = PlayerEditorSession.fromBundle(saved.get<Bundle>(PlayerEditorSession.KEY))
                val savedId = saved.get<Long>("recordId")?.takeIf { it >= 0 } ?: hintedSession?.recordId?.takeIf { it >= 0 }
                val source = withContext(io) {
                    val id = savedId ?: database.recordDao().getIdByPath(path)
                    id?.let { library.prepareEditorSource(it) }
                }
                val (record, sourceHash) = requireNotNull(source)
                val session = PlayerEditorSession.fromBundle(saved.get<Bundle>(PlayerEditorSession.KEY))
                saved["recordId"] = record.id
                val firstOpen = saved.get<Long>("sourceDuration") == null
                val incoming = session?.takeIf { it.recordId == record.id }?.interval(record.path, record.duration)
                if (firstOpen && session != null && incoming != null) {
                    saved["selectionStart"] = incoming.a; saved["selectionEnd"] = incoming.b
                    saved["cursor"] = session.position.coerceIn(0, record.duration)
                    saved["loop"] = incoming.repeat; saved["speed"] = session.speed.name; saved["zoom"] = session.zoom
                }
                // The service can replace the file while this process is gone. Start a fresh draft
                // for that new version rather than applying the old cut a second time.
                val previousHash = saved.get<String>("sourceHash")
                val unverifiedPlan = previousHash == null && saved.contains("draftSegments")
                if (!firstOpen && (
                        saved.get<Long>("sourceDuration")?.let { it != record.duration } == true ||
                        unverifiedPlan || previousHash?.let { it != sourceHash } == true ||
                        saved.get<Long>("sourceAdded")?.let { it != record.added } == true)) {
                    saved["path"] = record.path
                    saved.remove<Long>("selectionStart")
                    saved.remove<Long>("selectionEnd")
                    saved["draftAction"] = AudioEditAction.KEEP_RANGE.name
                    saved["cursor"] = 0L
                    saved.remove<String>("draftSegments"); saved.remove<ArrayList<Bundle>>("redoHistory"); saved.remove<Long>("sourceStart"); saved.remove<Long>("sourceEnd"); saved.remove<ArrayList<Bundle>>("undoHistory")
                    saved.remove<Long>("splitPosition")
                    saved.remove<ArrayList<String>>("splitNames")
                }
                saved["path"] = record.path
                val start = (saved.get<Long>("sourceStart") ?: 0).coerceIn(0, record.duration - 1)
                val end = (saved.get<Long>("sourceEnd") ?: record.duration).coerceIn(start + 1, record.duration)
                val segments = saved.get<String>("draftSegments")?.let { AudioSegments.decode(it, record.duration) }
                    ?: listOf(AudioSegment(start, end))
                var selection = EditorSelection(segments.timelineDuration)
                saved.get<Long>("selectionEnd")?.let { selection = selection.withEnd(it) }
                saved.get<Long>("selectionStart")?.let { selection = selection.withStart(it) }
                val action = saved.get<String>("draftAction")?.let { runCatching { AudioEditAction.valueOf(it) }.getOrNull() }
                    ?: AudioEditAction.KEEP_RANGE
                val draft = EditorDraft(selection, action, start, end, record.duration,
                    saved.get<Long>("splitPosition"), saved.get<ArrayList<String>>("splitNames"), segments)
                saved.get<ArrayList<Bundle>>("undoHistory")?.forEach { bundle ->
                    runCatching { decodeSnapshot(bundle, record.duration) }.getOrNull()?.let(history::add)
                }
                saved.get<ArrayList<Bundle>>("redoHistory")?.forEach { bundle ->
                    runCatching { decodeSnapshot(bundle, record.duration) }.getOrNull()?.let(future::add)
                }
                state = state.copy(record = record, draft = draft,
                    source = AudioEditSource(record.id, sourceHash, record.added, record.duration),
                    position = (saved.get<Long>("cursor") ?: saved.get<Long>("position") ?: 0).coerceIn(0, selection.duration),
                    zoomLevel = (saved.get<Float>("zoom") ?: 0f).coerceIn(0f, 20f),
                    loop = saved.get<Boolean>("loop") ?: state.loop,
                    playbackSpeed = saved.get<String>("speed")?.let { runCatching { PlaybackSpeed.valueOf(it) }.getOrNull() } ?: state.playbackSpeed,
                    initialTranscriptInteraction = session?.takeIf { incoming != null }?.transcript ?: state.initialTranscriptInteraction,
                    loading = false, canUndo = history.isNotEmpty(), canRedo = future.isNotEmpty())
                saved["sourceDuration"] = record.duration
                saved["sourceHash"] = sourceHash
                saved["sourceAdded"] = record.added
                saved["draftSegments"] = draft.encodedSegments
                saveHistory()
                prepareWaveform(record)
                if (record.format.lowercase() != "wav") {
                    val profile = withContext(io) { try { AudioEncoding.inspect(application, record.path, record.format.lowercase()) } catch (_: Exception) { null } }
                    state = state.copy(exportProfile = profile)
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (failure: Exception) {
                timber.log.Timber.w(failure, "Cannot load audio editor")
                state = state.copy(loading = false, error = application.getString(R.string.editor_load_failed))
            }
        }
    }

    /** NavBackStackEntry and Hilt ViewModels have distinct SavedStateHandles. Copy the handoff
     * before the asynchronous record lookup resumes; never overwrite an existing editor draft. */
    fun seedSession(session: PlayerEditorSession?) {
        if (session != null && saved.get<Long>("sourceDuration") == null && saved.get<Bundle>(PlayerEditorSession.KEY) == null)
            saved[PlayerEditorSession.KEY] = session.toBundle()
    }

    fun seek(position: Long) {
        val record = state.record ?: return
        pause()
        state = state.copy(position = position.coerceIn(0, state.duration))
        saved["cursor"] = state.position
    }

    fun setStart(value: Long) = changeSelection { it.withStart(value) }
    fun setEnd(value: Long) = changeSelection { it.withEnd(value) }
    fun resetSelection() {
        val duration = state.draft?.selection?.duration ?: return
        changeSelection { EditorSelection(duration) }
        state = state.copy(wordSelectionRevision = state.wordSelectionRevision + 1)
    }
    fun undo() {
        pause()
        finishSelectionGesture()
        val previous = history.removeLastOrNull() ?: return
        future.add(snapshot())
        state = state.copy(position = previous.position, zoomLevel = previous.zoom)
        setDraft(previous.draft)
        saveHistory()
    }
    fun redo() {
        pause()
        finishSelectionGesture()
        val next = future.removeLastOrNull() ?: return
        history.add(snapshot())
        state = state.copy(position = next.position, zoomLevel = next.zoom)
        setDraft(next.draft)
        saveHistory()
    }
    fun deleteSelection() = applyDelete(JoinTransition(false))
    fun applyDelete(options: JoinTransition) {
        pause(); finishSelectionGesture()
        val draft = state.draft ?: return
        if (draft.selection.length == state.duration) return
        val next = runCatching { draft.deleteSelection(options) }.getOrElse { editError(); return }
        rememberStep()
        val selection = draft.selection
        val point = when {
            state.position <= selection.start -> state.position
            state.position >= selection.end -> state.position - selection.length - (draft.selection.duration - selection.length - next.selection.duration)
            else -> selection.start
        }
        state = state.copy(position = point.coerceIn(0, next.selection.duration))
        setDraft(next)
    }
    private fun editError() { state = state.copy(error = getApplication<Application>().getString(R.string.edit_failed)) }
    private fun commitDraft(next: EditorDraft, position: Long = state.position) {
        if (next == state.draft) return
        rememberStep()
        state = state.copy(position = position.coerceIn(0, next.selection.duration))
        setDraft(next)
    }
    fun amplify(db: Float) = applyLevel(LevelChange(db, smooth = false))
    fun applyLevel(change: LevelChange) {
        pause(); finishSelectionGesture()
        val draft = state.draft ?: return
        val next = runCatching { draft.level(change) }.getOrElse { editError(); return }
        commitDraft(next)
    }
    fun applyTrim(options: CutTransitions) {
        pause(); finishSelectionGesture()
        val draft = state.draft ?: return
        val next = runCatching { draft.trim(options) }.getOrElse { editError(); return }
        commitDraft(next, state.position - draft.selection.start)
    }
    fun previewDelete(options: JoinTransition) {
        if (state.isPlaying || state.previewPreparing) { pause(); return }
        val draft = state.draft ?: return
        val next = runCatching { draft.deleteSelection(options) }.getOrElse { editError(); return }
        val center = draft.selection.start.coerceIn(0, next.selection.duration)
        val start = (center - 2000).coerceAtLeast(0).coerceAtMost(next.selection.duration - 1)
        val end = (center + 2000).coerceIn(start + 1, next.selection.duration)
        renderPreview(next.copy(selection = EditorSelection(next.selection.duration, start, end)), true)
    }
    fun previewTrim(options: CutTransitions) {
        if (state.isPlaying || state.previewPreparing) { pause(); return }
        val draft = state.draft ?: return
        val next = runCatching { draft.trim(options) }.getOrElse { editError(); return }
        renderPreview(next, true)
    }
    fun tapBoundary(time: Long, start: Boolean) {
        pause(); finishSelectionGesture()
        val draft = state.draft ?: return
        val target = time.coerceIn(0, state.duration)
        val moveStart = if (start) target < draft.selection.end else target <= draft.selection.start
        val next = draft.select(if (moveStart) draft.selection.withStart(target) else draft.selection.withEnd(target))
        if (next != draft) rememberStep()
        state = state.copy(position = target)
        setDraft(next)
    }
    fun checkGain(db: Float) = checkLevel(LevelChange(db, smooth = false))
    fun checkLevel(change: LevelChange) {
        gainJob?.cancel()
        val record = state.record ?: return
        val draft = state.draft ?: return
        state = state.copy(gainChecking = true, gainClipping = null, gainCheckFailed = false)
        gainJob = viewModelScope.launch {
            try {
                delay(250)
                val clipped = withContext(io) {
                    val coroutine = coroutineContext
                    previewCache.clipping(record.path, record.duration,
                        draft.level(change).segments.slice(draft.selection.start, draft.selection.end)) { coroutine.ensureActive() }
                }
                state = state.copy(gainClipping = clipped, gainChecking = false)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) { state = state.copy(gainChecking = false, gainCheckFailed = true) }
        }
    }
    fun closeAnalysis() {
        analysisGeneration++
        analysisJob?.cancel()
        stopPreview()
        state = state.copy(analyzing = false, analysisError = "", pausePlan = null)
    }
    fun autoGain() {
        val record = state.record ?: return
        val draft = state.draft ?: return
        stopPreview(); gainJob?.cancel(); analysisJob?.cancel()
        val generation = ++analysisGeneration
        state = state.copy(analyzing = true, gainChecking = false, analysisError = "")
        analysisJob = viewModelScope.launch {
            try {
                val peak = withContext(io) {
                    val coroutine = coroutineContext
                    previewCache.peak(record.path, record.duration,
                        draft.segments.slice(draft.selection.start, draft.selection.end)) { coroutine.ensureActive() }
                }
                if (generation != analysisGeneration || state.draft != draft) return@launch
                val db = if (peak > 0) (20 * kotlin.math.log10(32767 * Math.pow(10.0, -1.0 / 20) / peak)) else 0.0
                state = state.copy(analyzing = false, autoGainDb = db.toFloat().coerceIn(-24f, 24f),
                    autoGainRevision = state.autoGainRevision + 1)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                if (generation == analysisGeneration) state = state.copy(analyzing = false,
                    analysisError = getApplication<Application>().getString(R.string.editor_analysis_failed))
            } finally {
                if (generation == analysisGeneration) state = state.copy(analyzing = false)
            }
        }
    }
    fun analyzePauses() {
        val record = state.record ?: return
        val draft = state.draft ?: return
        val source = state.source ?: return
        stopPreview(); gainJob?.cancel(); analysisJob?.cancel()
        val generation = ++analysisGeneration
        state = state.copy(analyzing = true, pausePlan = null, analysisError = "")
        analysisJob = viewModelScope.launch {
            try {
                val plan = withContext(io) {
                    val coroutine = coroutineContext
                    val check = { coroutine.ensureActive() }
                    val selection = draft.selection
                    val cuts = previewCache.pauses(record.path, record.duration,
                        draft.segments.slice(selection.start, selection.end), check).map {
                        PauseRange(it.start + selection.start, minOf(it.end + selection.start, selection.end))
                    }
                    val transcript = library.readTimedTranscript(record.id)
                    if (transcript != null && transcript.sourceHash.isNotEmpty()) require(transcript.sourceHash == source.sha256)
                    val words = transcript?.let {
                        com.dimowner.audiorecorder.v2.transcription.SearchableTranscript(it.text, it.words())
                            .onTimeline(draft.segments, check).timedWords.map { word ->
                                PauseRange(word.startMs, maxOf(word.startMs + 1, word.endMs))
                            }
                    }.orEmpty()
                    val safeCuts = PauseRemoval.protect(cuts, words, check)
                    val after = draft.cutPauses(safeCuts)
                    PauseCutPlan(draft, after, safeCuts)
                }
                if (generation == analysisGeneration && state.draft == draft)
                    state = state.copy(analyzing = false, pausePlan = plan)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                timber.log.Timber.w(error, "Pause analysis failed")
                if (generation == analysisGeneration) state = state.copy(analyzing = false,
                    analysisError = getApplication<Application>().getString(R.string.editor_analysis_failed))
            } finally {
                if (generation == analysisGeneration) state = state.copy(analyzing = false)
            }
        }
    }
    fun previewPauseCuts() {
        val plan = state.pausePlan?.takeIf { it.before == state.draft } ?: return
        if (state.isPlaying || state.previewPreparing) { stopPreview(); return }
        renderPreview(plan.after, true)
    }
    fun applyPauseCuts() {
        val plan = state.pausePlan?.takeIf { it.before == state.draft && it.cuts.isNotEmpty() } ?: return
        val position = PauseRemoval.positionAfter(state.position, plan.cuts)
        closeAnalysis(); pause(); finishSelectionGesture()
        commitDraft(plan.after, position)
    }
    fun closeGain() { gainJob?.cancel(); closeAnalysis(); state = state.copy(gainChecking = false, gainClipping = null) }
    fun previewGain(db: Float) = previewLevel(LevelChange(db, smooth = false))
    fun previewLevel(change: LevelChange) {
        val draft = state.draft ?: return
        if (state.isPlaying || state.previewPreparing) { pause(); return }
        val next = runCatching { draft.level(change) }.getOrElse { editError(); return }
        renderPreview(next)
    }
    fun beginSelectionGesture() { if (gesture == null) { pause(); gesture = snapshot() } }
    fun finishSelectionGesture() {
        val before = gesture ?: return
        gesture = null
        if (before.draft != state.draft) { future.clear(); history.add(before); saveHistory() }
    }
    private fun snapshot() = EditorSnapshot(requireNotNull(state.draft), state.position, state.zoomLevel)
    private fun rememberStep() { if (gesture == null) { future.clear(); history.add(snapshot()); saveHistory() } }

    fun setSelection(start: Long, end: Long) = changeSelection {
        val first = start.coerceIn(0, it.duration - 1)
        EditorSelection(it.duration, first, end.coerceIn(first + 1, it.duration))
    }
    private fun changeSelection(change: (EditorSelection) -> EditorSelection) {
        val draft = state.draft ?: return
        pause()
        val next = draft.select(change(draft.selection))
        if (next == draft) return
        rememberStep()
        setDraft(next)
    }

    fun selectAction(action: AudioEditAction) {
        pause()
        finishSelectionGesture()
        val draft = state.draft ?: return
        if (action == AudioEditAction.RESTORE) { beforeRestore = draft; setDraft(draft.copy(action = action)); return }
        if (action == AudioEditAction.SPLIT) return
        val start = if (action == AudioEditAction.DELETE_BEFORE) state.position else if (action == AudioEditAction.KEEP_RANGE) draft.selection.start else 0L
        val end = if (action == AudioEditAction.DELETE_AFTER) state.position else if (action == AudioEditAction.KEEP_RANGE) draft.selection.end else state.duration
        if (start >= end || start == 0L && end == state.duration) return
        val next = runCatching { draft.crop(start, end) }.getOrElse { editError(); return }
        rememberStep()
        state = state.copy(position = (state.position - start).coerceIn(0, next.selection.duration))
        setDraft(next)
    }

    fun stageSplit(at: Long, names: List<String>) {
        pause()
        finishSelectionGesture()
        val draft = state.draft ?: return
        require(at in 1 until state.duration && names.size == 2)
        rememberStep()
        setDraft(draft.copy(action = AudioEditAction.SPLIT, splitPosition = at, splitNames = names))
    }
    fun cancelRestore() { state.draft?.let { setDraft(beforeRestore ?: it.copy(action = if (it.splitNames != null) AudioEditAction.SPLIT else AudioEditAction.KEEP_RANGE)) }; beforeRestore = null }

    private fun setDraft(draft: EditorDraft) {
        state = state.copy(draft = draft)
        saved["draftSegments"] = draft.encodedSegments
        saved["selectionStart"] = draft.selection.a
        saved["selectionEnd"] = draft.selection.b
        saved["draftAction"] = draft.action.name
        saved["sourceStart"] = draft.sourceStart; saved["sourceEnd"] = draft.sourceEnd
        saved["sourceDuration"] = draft.originalDuration; saved["cursor"] = state.position; saved["zoom"] = state.zoomLevel
        saved["splitPosition"] = draft.splitPosition
        saved["splitNames"] = draft.splitNames?.let { ArrayList(it) }
    }

    private fun encodeSnapshot(snapshot: EditorSnapshot) = Bundle().apply {
        val d = snapshot.draft
        putLongArray("values", longArrayOf(d.sourceStart, d.sourceEnd, d.selection.start, d.selection.end, snapshot.position))
        putBoolean("hasA", d.selection.a != null); putBoolean("hasB", d.selection.b != null)
        putString("segments", d.encodedSegments)
        putString("action", d.action.name); putFloat("zoom", snapshot.zoom)
        d.splitPosition?.let { putLong("split", it) }; d.splitNames?.let { putStringArrayList("names", ArrayList(it)) }
    }
    private fun saveHistory() {
        while (history.size > 100) history.removeAt(0)
        while (future.size > 100) future.removeAt(0)
        // SavedState travels through Binder. Bound its total size as well as the step count.
        fun weight(step: EditorSnapshot) = step.draft.encodedSegments.length * 2 +
            step.draft.splitNames.orEmpty().sumOf { it.length * 2 } + 256
        while (history.sumOf(::weight) + future.sumOf(::weight) > 200_000 && history.size + future.size > 0) {
            if (history.size >= future.size) history.removeAt(0) else future.removeAt(0)
        }
        saved["undoHistory"] = ArrayList(history.map(::encodeSnapshot))
        saved["redoHistory"] = ArrayList(future.map(::encodeSnapshot))
        state = state.copy(canUndo = history.isNotEmpty(), canRedo = future.isNotEmpty())
    }
    private fun decodeSnapshot(bundle: Bundle, duration: Long): EditorSnapshot {
        val v = requireNotNull(bundle.getLongArray("values"))
        val segments = bundle.getString("segments")?.let { AudioSegments.decode(it, duration) }
            ?: listOf(AudioSegment(v[0], v[1]))
        return EditorSnapshot(EditorDraft(EditorSelection(segments.timelineDuration,
            v[2].takeIf { !bundle.containsKey("hasA") || bundle.getBoolean("hasA") },
            v[3].takeIf { !bundle.containsKey("hasB") || bundle.getBoolean("hasB") }),
            AudioEditAction.valueOf(requireNotNull(bundle.getString("action"))), v[0], v[1], duration,
            if (bundle.containsKey("split")) bundle.getLong("split") else null, bundle.getStringArrayList("names"), segments), v[4], bundle.getFloat("zoom"))
    }

    fun viewport(position: Long, zoomLevel: Float) {
        val record = state.record ?: return
        pause()
        state = state.copy(position = position.coerceIn(0, state.duration), zoomLevel = zoomLevel.coerceIn(0f, 20f))
        saved["cursor"] = state.position
        saved["zoom"] = state.zoomLevel
    }

    fun toggleLoop() {
        state = state.copy(loop = !state.loop)
        saved["loop"] = state.loop
        player?.repeatMode = if (state.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    fun speed(value: PlaybackSpeed) {
        state = state.copy(playbackSpeed = value)
        saved["speed"] = value.name
        player?.setPlaybackSpeed(value.value)
    }

    /** Media3 clips the original for simple cuts; sample edits use the session's PCM preview. */
    fun preview() {
        if (state.isPlaying || state.previewPreparing) { pause(); return }
        val draft = state.draft ?: return
        if (draft.segments.needsPcm) renderPreview(draft) else startPreview()
    }
    private fun renderPreview(draft: EditorDraft, audition: Boolean = false) {
        stopPreview()
        val record = state.record ?: return
        val planned = draft.segments.slice(draft.selection.start, draft.selection.end)
        if (!audition || auditionSegments != planned) auditionResume = 0L
        auditionSegments = if (audition) planned else null
        state = state.copy(previewPreparing = true)
        val generation = previewGeneration
        previewJob = viewModelScope.launch {
            try {
                val output = withContext(io) {
                    val coroutine = coroutineContext
                    previewCache.render(record.path, record.duration, planned) { coroutine.ensureActive() }
                }
                state = state.copy(previewPreparing = false)
                startPreview(output.audio.file, draft.selection.start, draft.selection, audition)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (failure: Exception) {
                state = state.copy(error = getApplication<Application>().getString(R.string.editor_preview_failed))
            } finally { if (generation == previewGeneration) state = state.copy(previewPreparing = false) }
        }
    }
    private fun startPreview(rendered: File? = null, renderedOffset: Long = 0, previewRange: EditorSelection? = null, audition: Boolean = false) {
        val record = state.record ?: return
        val selection = previewRange ?: state.draft?.selection ?: return
        activePreviewSelection = selection
        auditionPreview = audition
        try {
            val preview = player ?: playerFactory.create().also {
                it.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
                it.setHandleAudioBecomingNoisy(true)
                it.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        val active = player.playWhenReady && player.playbackState != Player.STATE_ENDED &&
                            player.playbackState != Player.STATE_IDLE
                        state = state.copy(isPlaying = active)
                        if (player.playbackState == Player.STATE_ENDED && auditionPreview) auditionResume = 0
                        if (player.playbackState == Player.STATE_ENDED && !auditionPreview) {
                            state = state.copy(position = activePreviewSelection?.end ?: state.position)
                            saved["cursor"] = state.position
                        }
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        timber.log.Timber.w(error, "Editor preview failed")
                        state = state.copy(isPlaying = false, error = getApplication<Application>().getString(R.string.editor_preview_failed))
                    }
                })
                player = it
            }
            val path = rendered?.path ?: LibraryPaths.resolve(getApplication(), record.path)
            val uri = if (path.startsWith("content://") || path.startsWith("file://")) path.toUri() else Uri.fromFile(File(path))
            val sourceStart = if (rendered != null) -renderedOffset else state.draft!!.segments.first().start
            val item = MediaItem.Builder().setUri(uri).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(sourceStart + selection.start)
                    .setEndPositionMs(sourceStart + selection.end).build()).build()
            previewStart = selection.start
            val offset = if (audition) auditionResume.takeIf { it in 0 until selection.length } ?: 0L
                else if (state.position in selection.start until selection.end) state.position - selection.start else 0L
            preview.setMediaItem(item, offset)
            preview.repeatMode = if (state.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            preview.setPlaybackSpeed(state.playbackSpeed.value)
            preview.prepare()
            preview.play()
            state = state.copy(position = if (audition) state.position else selection.start + offset, isPlaying = true)
            progressJob?.cancel()
            progressJob = viewModelScope.launch {
                var previousRaw = C.TIME_UNSET
                var anchor = 0L
                var anchorTime = 0L
                while (state.isPlaying) {
                    val raw = preview.currentPosition
                    val now = SystemClock.elapsedRealtime()
                    if (raw != previousRaw || !preview.isPlaying) {
                        previousRaw = raw; anchor = raw; anchorTime = now
                    }
                    val elapsed = if (preview.isPlaying) ((now - anchorTime) * state.playbackSpeed.value).toLong() else 0
                    if (!auditionPreview) state = state.copy(position = (previewStart + anchor + elapsed).coerceIn(selection.start, selection.end))
                    delay(33)
                }
            }
        } catch (failure: RuntimeException) {
            timber.log.Timber.w(failure, "Cannot start editor preview")
            state = state.copy(isPlaying = false, error = getApplication<Application>().getString(R.string.editor_preview_failed))
        }
    }

    fun pause() {
        previewGeneration++
        previewJob?.cancel()
        state = state.copy(previewPreparing = false)
        val selection = activePreviewSelection
        if (auditionPreview && state.isPlaying && player != null) auditionResume = player!!.currentPosition.coerceAtLeast(0)
        val position = if (!auditionPreview && state.isPlaying && player != null && selection != null)
            (previewStart + player!!.currentPosition).coerceIn(selection.start, selection.end) else state.position
        progressJob?.cancel()
        player?.pause()
        state = state.copy(isPlaying = false, position = position)
        saved["cursor"] = position
    }

    fun stop() {
        val selection = state.draft?.selection ?: return
        stopPreview()
        state = state.copy(position = selection.start)
        saved["cursor"] = selection.start
    }

    fun stopPreview() {
        pause()
        player?.release()
        player = null
    }

    suspend fun prepareSave() {
        closeAnalysis()
        analysisJob?.cancelAndJoin()
        stopPreview()
        previewJob?.cancelAndJoin()
        waveformJob?.cancelAndJoin()
        gainJob?.cancelAndJoin()
    }

    fun dismissError() { state = state.copy(error = "") }

    fun rename(value: String) {
        val record = state.record ?: return
        if (state.isRenaming) return
        val name = value.trim()
        if (name == record.name) return
        if (!SafStorage.validName(name)) {
            state = state.copy(error = getApplication<Application>().getString(R.string.editor_rename_failed))
            return
        }
        state = state.copy(isRenaming = true)
        viewModelScope.launch {
            try {
                stopPreview()
                val renamed = withContext(io) {
                    check(operations.rename(record.id, name).isSuccess)
                    requireNotNull(database.recordDao().getRecordById(record.id))
                }
                saved["path"] = renamed.path
                state = state.copy(record = renamed)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (failure: Exception) {
                timber.log.Timber.w(failure, "Cannot rename recording in editor")
                state = state.copy(error = getApplication<Application>().getString(R.string.editor_rename_failed))
            } finally { state = state.copy(isRenaming = false) }
        }
    }

    private fun prepareWaveform(record: RecordEntity) {
        // The persisted player amplitudes are the canonical shape. Decode once only when absent.
        state = state.copy(waveformLoading = true)
        waveformJob = viewModelScope.launch {
            try {
                val result = withContext(io) {
                    val coroutine = coroutineContext
                    val amplitudes = if (record.amps.isNotEmpty()) adjustWaveformHeights(record.amps) else {
                        val bins = (record.duration / 10).coerceIn(1600, 262144).toInt()
                        EditorWaveformLoader().load(getApplication(), record.path, 0, record.duration, bins) {
                            coroutine.ensureActive()
                        }.amplitudes
                    }
                    coroutine.ensureActive()
                    CachedWaveform(amplitudes)
                }
                state = state.copy(waveform = result)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (failure: Exception) { timber.log.Timber.d(failure, "Editor waveform unavailable")
            } finally { state = state.copy(waveformLoading = false) }
        }
    }

    override fun onCleared() {
        waveformJob?.cancel(); gainJob?.cancel(); analysisJob?.cancel()
        val pendingPreview = previewJob
        stopPreview()
        CoroutineScope(io).launch { pendingPreview?.join(); gainJob?.join(); analysisJob?.join(); previewCache.clear() }
    }
}
