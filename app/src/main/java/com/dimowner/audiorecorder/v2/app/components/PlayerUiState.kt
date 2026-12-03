package com.dimowner.audiorecorder.v2.app.components

import com.dimowner.audiorecorder.v2.audio.PlaybackInterval
import com.dimowner.audiorecorder.v2.data.model.PlaybackSpeed

/** Presentation shared by the main and library players; contains no recorder or dialog state. */
data class PlayerUiState(
    val recordId: Long = -1,
    val recordName: String = "",
    val recordPath: String = "",
    val time: String = "",
    val startTime: String = "",
    val endTime: String = "",
    val progress: Float = 0f,
    val showPause: Boolean = false,
    val showStop: Boolean = false,
    val waveformState: WaveformState = WaveformState(),
    val playbackSpeed: PlaybackSpeed = PlaybackSpeed.NORMAL,
    val playbackInterval: PlaybackInterval? = null,
    val queueCounter: String = "",
)

sealed interface PlaybackAction {
    data object Reload : PlaybackAction
    data class LoadAndPlayAt(val millis: Long) : PlaybackAction
    data object LoadAndPlay : PlaybackAction
    data object Play : PlaybackAction
    data object Pause : PlaybackAction
    data object Stop : PlaybackAction
    data object SeekStart : PlaybackAction
    data class SeekProgress(val millis: Long) : PlaybackAction
    data class SeekEnd(val millis: Long) : PlaybackAction
    data class SetProgress(val progress: Float) : PlaybackAction
    data class Speed(val speed: PlaybackSpeed) : PlaybackAction
    data object ToggleRepeat : PlaybackAction
}
