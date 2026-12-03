package com.dimowner.audiorecorder.v2.app

import android.content.Intent
import androidx.annotation.Keep
import android.os.Parcelable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.dimowner.audiorecorder.v2.audio.RecordingOwnership
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.navigation.Routes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.parcelize.Parcelize
import javax.inject.Inject

@Keep
@Parcelize
data class AppLaunchRequest(
    val id: Long = 0,
    val destination: String = Routes.HOME_SCREEN,
    val navigationHandled: Boolean = true,
    val record: Boolean = false,
    val systemAudio: Boolean = false,
) : Parcelable

/** Activity launches are consumed once; screen returns and recreation never manufacture a launch. */
@HiltViewModel
class AppLaunchViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val prefs: PrefsV2,
    private val recording: RecordingOwnership,
) : ViewModel() {
    companion object {
        const val SHOW_QUEUE = "com.dimowner.audiorecorder.SHOW_PLAYBACK_QUEUE"
        const val SHOW_PLAYER = "com.dimowner.audiorecorder.SHOW_PLAYER"
        private const val REQUEST = "app.launch.request"
    }
    val state = saved.getStateFlow(REQUEST, AppLaunchRequest())

    fun accept(intent: Intent) {
        if (prefs.isFirstRun) return
        val autoRecord = intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
            prefs.startRecordingOnLaunch && !recording.active.value
        val destination = when {
            intent.action == SHOW_QUEUE -> Routes.RECORDS_SCREEN
            intent.action == SHOW_PLAYER || autoRecord -> Routes.HOME_SCREEN
            else -> return
        }
        saved[REQUEST] = AppLaunchRequest(state.value.id + 1, destination, navigationHandled = false,
            record = autoRecord, systemAudio = autoRecord && prefs.settingAudioSource.isSystemAudio)
    }
    fun navigationHandled(id: Long) {
        if (state.value.id == id) saved[REQUEST] = state.value.copy(navigationHandled = true)
    }
    fun recordingHandled(id: Long) {
        if (state.value.id == id) saved[REQUEST] = state.value.copy(record = false)
    }
}
