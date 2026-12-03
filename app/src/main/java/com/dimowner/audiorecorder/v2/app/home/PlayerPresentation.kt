package com.dimowner.audiorecorder.v2.app.home

import com.dimowner.audiorecorder.v2.app.components.PlaybackAction
import com.dimowner.audiorecorder.v2.app.components.PlayerUiState

fun HomeScreenState.toPlayerUiState() = PlayerUiState(recordId, recordName, recordPath,
    time, startTime, endTime, progress, showPause, showStop, waveformState, playbackSpeed, playbackInterval, queueCounter)

/** Adapts shared player actions at the owning route, keeping library UI independent of Home. */
internal fun HomeViewModel.dispatchPlaybackAction(action: PlaybackAction) {
    when (action) {
        PlaybackAction.Reload -> onAction(HomeScreenAction.ReloadEditedRecord)
        is PlaybackAction.LoadAndPlayAt -> onAction(HomeScreenAction.LoadActiveRecordAndPlayAt(action.millis))
        PlaybackAction.LoadAndPlay -> onAction(HomeScreenAction.LoadActiveRecordAndPlay)
        PlaybackAction.Play -> onAction(HomeScreenAction.OnPlayClick)
        PlaybackAction.Pause -> handlePlaybackPauseClick()
        PlaybackAction.Stop -> handlePlaybackStopClick()
        PlaybackAction.SeekStart -> handleSeekStart()
        is PlaybackAction.SeekProgress -> handleSeekProgress(action.millis)
        is PlaybackAction.SeekEnd -> handleSeekEnd(action.millis)
        is PlaybackAction.SetProgress -> handleProgressBarStateChange(action.progress)
        is PlaybackAction.Speed -> handlePlaybackSpeedClick(action.speed)
        PlaybackAction.ToggleRepeat -> togglePlaybackRepeat()
    }
}
