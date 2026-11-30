package com.dimowner.audiorecorder.v2.app.editor

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import com.dimowner.audiorecorder.v2.app.components.TimelineWaveform
import com.dimowner.audiorecorder.v2.app.components.TimelineWaveformState
import com.dimowner.audiorecorder.v2.editing.AudioEditAction
import com.dimowner.audiorecorder.v2.transcription.AudioBookmark

@Composable
internal fun EditorWaveform(state: AudioEditorState, enabled: Boolean, height: Dp,
    onSeek: (Long) -> Unit, onStart: (Long) -> Unit, onEnd: (Long) -> Unit,
    onViewport: (Long, Float) -> Unit, onSelectionGestureStart: () -> Unit = {},
    onSelectionGestureEnd: () -> Unit = {}, onTap: (Long, Boolean) -> Unit = { time, _ -> onSeek(time) },
    bookmarks: List<AudioBookmark> = emptyList(), onBookmark: (AudioBookmark?, Boolean) -> Unit = { _, _ -> },
    onBookmarkMove: (AudioBookmark, Long, () -> Unit) -> Unit = { _, _, finished -> finished() }, onBookmarkDragStart: () -> Unit = {},
    onBookmarkGroup: (List<AudioBookmark>) -> Unit = {}, focusedBookmarkId: String? = null) {
    val record = state.record ?: return
    val draft = state.draft ?: return
    TimelineWaveform(TimelineWaveformState(record.duration, state.duration, state.position, state.zoomLevel,
        draft.selection.a, draft.selection.b, state.waveform, draft.segments, draft.splitPosition,
        draft.action != AudioEditAction.RESTORE && draft.selection.hasMarkers, bookmarks, record.path), enabled, height, onSeek, onStart, onEnd, onViewport,
        onSelectionGestureStart, onSelectionGestureEnd, onTap = onTap, onBookmark = onBookmark, onBookmarkMove = onBookmarkMove,
        onBookmarkDragStart = onBookmarkDragStart, onBookmarkGroup = onBookmarkGroup, focusedBookmarkId = focusedBookmarkId)
}
