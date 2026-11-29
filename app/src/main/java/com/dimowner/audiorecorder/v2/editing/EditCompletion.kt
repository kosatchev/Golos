package com.dimowner.audiorecorder.v2.editing

import androidx.lifecycle.SavedStateHandle

/** A completed service result belongs only to the editor that submitted it. */
internal class EditCompletion(private val saved: SavedStateHandle) {
    fun started(revision: Long) { saved[KEY] = revision }
    fun failed() { saved.remove<Long>(KEY) }
    fun take(state: AudioEditState): Boolean {
        val revision = saved.get<Long>(KEY) ?: return false
        if (state.busy) return false
        if (state.revision > revision) { failed(); return true }
        if (state.error.isNotEmpty()) failed()
        return false
    }
    companion object { private const val KEY = "edit.awaitingRevision" }
}
