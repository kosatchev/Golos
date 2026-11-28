package com.dimowner.audiorecorder.v2.app.home

import androidx.compose.runtime.State
import com.dimowner.audiorecorder.v2.app.components.PlaybackAction
import kotlinx.coroutines.flow.SharedFlow

interface HomePresentation {
    val state: State<HomeScreenState>
    val event: SharedFlow<HomeScreenEvent?>
    fun onAction(action: HomeScreenAction)
    fun onPlaybackAction(action: PlaybackAction)
}
