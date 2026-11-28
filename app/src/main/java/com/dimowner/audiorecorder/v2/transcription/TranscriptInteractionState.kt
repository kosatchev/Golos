package com.dimowner.audiorecorder.v2.transcription

import android.os.Bundle
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable

/** Screen-independent search/word-selection state; time bounds remain owned by the player/editor. */
data class TranscriptInteractionSnapshot(val searchOpen: Boolean = false, val query: String = "",
    val withinSelection: Boolean = false, val selectingWords: Boolean = false, val activeMatch: Int = 0) {
    fun toBundle() = Bundle().apply {
        putBoolean("open", searchOpen); putString("query", query); putBoolean("scope", withinSelection)
        putBoolean("words", selectingWords); putInt("match", activeMatch)
    }
    companion object {
        fun fromBundle(bundle: Bundle?) = if (bundle == null) TranscriptInteractionSnapshot() else
            TranscriptInteractionSnapshot(bundle.getBoolean("open"), bundle.getString("query").orEmpty(),
                bundle.getBoolean("scope"), bundle.getBoolean("words"), bundle.getInt("match").coerceAtLeast(0))
    }
}

@Stable
class TranscriptInteractionState(initial: TranscriptInteractionSnapshot = TranscriptInteractionSnapshot()) {
    var open by mutableStateOf(initial.searchOpen)
    var query by mutableStateOf(initial.query)
    var withinSelection by mutableStateOf(initial.withinSelection)
    var selectingWords by mutableStateOf(initial.selectingWords)
    var active by mutableIntStateOf(initial.activeMatch)
    fun snapshot() = TranscriptInteractionSnapshot(open, query, withinSelection, selectingWords, active)
    companion object {
        val Saver = Saver<TranscriptInteractionState, Bundle>(save = { it.snapshot().toBundle() },
            restore = { TranscriptInteractionState(TranscriptInteractionSnapshot.fromBundle(it)) })
    }
}

@Composable
fun rememberTranscriptInteractionState(key: Any, initial: TranscriptInteractionSnapshot = TranscriptInteractionSnapshot()) =
    rememberSaveable(key, saver = TranscriptInteractionState.Saver) { TranscriptInteractionState(initial) }
