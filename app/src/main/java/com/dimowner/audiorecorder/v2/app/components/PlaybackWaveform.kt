package com.dimowner.audiorecorder.v2.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import com.dimowner.audiorecorder.v2.app.home.HomeScreenAction
import com.dimowner.audiorecorder.v2.app.home.HomeScreenState
import com.dimowner.audiorecorder.v2.editing.AudioSegment

@Composable internal fun PlaybackWaveform(state: HomeScreenState, height: Dp, onAction: (HomeScreenAction) -> Unit) {
    val duration = state.waveformState.durationMills
    if (duration <= 0) return
    val waveform = remember(state.waveformState.waveformData) { CachedWaveform(state.waveformState.waveformData) }
    val segments = remember(duration) { listOf(AudioSegment(0, duration)) }
    TimelineWaveform(TimelineWaveformState(duration, duration, state.waveformState.progressMills,
        state.playbackZoom, state.playbackInterval?.a, state.playbackInterval?.b, waveform, segments),
        true, height, onSeek = { onAction(HomeScreenAction.OnSeekProgress(it)) },
        onStart = { onAction(HomeScreenAction.SetPlaybackMarker(it, true)) },
        onEnd = { onAction(HomeScreenAction.SetPlaybackMarker(it, false)) },
        onViewport = { position, zoom -> onAction(HomeScreenAction.SetPlaybackViewport(position, zoom)) },
        onSelectionGestureStart = { onAction(HomeScreenAction.BeginBoundaryDrag) },
        onSelectionGestureEnd = { onAction(HomeScreenAction.EndBoundaryDrag) },
        onScrubStart = { onAction(HomeScreenAction.OnSeekStart) },
        onScrubEnd = { onAction(HomeScreenAction.OnSeekEnd(it)) },
        onTap = { time, start -> onAction(HomeScreenAction.SetPlaybackMarker(time, start, true)) })
}
