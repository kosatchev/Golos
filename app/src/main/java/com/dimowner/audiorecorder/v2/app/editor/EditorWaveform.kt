package com.dimowner.audiorecorder.v2.app.editor

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import com.dimowner.audiorecorder.v2.app.components.TimelineWaveform
import com.dimowner.audiorecorder.v2.app.components.TimelineWaveformState
import com.dimowner.audiorecorder.v2.editing.AudioEditAction

@Composable
internal fun EditorWaveform(state: AudioEditorState, enabled: Boolean, height: Dp,
    onSeek: (Long) -> Unit, onStart: (Long) -> Unit, onEnd: (Long) -> Unit,
    onViewport: (Long, Float) -> Unit, onSelectionGestureStart: () -> Unit = {},
    onSelectionGestureEnd: () -> Unit = {}, onTap: (Long, Boolean) -> Unit = { time, _ -> onSeek(time) }) {
    val record = state.record ?: return
    val draft = state.draft ?: return
    TimelineWaveform(TimelineWaveformState(record.duration, state.duration, state.position, state.zoomLevel,
        draft.selection.start, draft.selection.end, state.waveform, draft.segments, draft.splitPosition,
        draft.action != AudioEditAction.RESTORE), enabled, height, onSeek, onStart, onEnd, onViewport,
        onSelectionGestureStart, onSelectionGestureEnd, onTap = onTap)
}
