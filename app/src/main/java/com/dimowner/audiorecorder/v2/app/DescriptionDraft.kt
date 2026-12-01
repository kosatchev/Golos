package com.dimowner.audiorecorder.v2.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver
import com.dimowner.audiorecorder.AppConstantsV2.RECORD_DESCRIPTION_MAX_LENGTH

/** Late metadata may populate an untouched field, never replace the user's input. */
internal class DescriptionDraft(initial: String, edited: Boolean = false) {
    var text by mutableStateOf(initial)
        private set
    var edited by mutableStateOf(edited)
        private set
    fun acceptInitial(value: String) { if (!edited) text = value }
    fun edit(value: String) {
        if (value.length <= RECORD_DESCRIPTION_MAX_LENGTH) { text = value; edited = true }
    }
    companion object {
        val Saver = listSaver<DescriptionDraft, Any>(
            save = { listOf(it.text, it.edited) },
            restore = { DescriptionDraft(it[0] as String, it[1] as Boolean) })
    }
}
