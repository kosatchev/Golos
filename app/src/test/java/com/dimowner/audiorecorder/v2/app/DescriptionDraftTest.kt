package com.dimowner.audiorecorder.v2.app

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.*
import org.junit.Test

class DescriptionDraftTest {
    @Test fun lateMetadataPopulatesAnUntouchedField() {
        val draft = DescriptionDraft("")
        draft.acceptInitial("loaded note")
        assertEquals("loaded note", draft.text)
    }
    @Test fun lateMetadataNeverReplacesTypedOrDeliberatelyClearedText() {
        val draft = DescriptionDraft("")
        draft.edit("my note")
        draft.acceptInitial("old file tag")
        assertEquals("my note", draft.text)
        draft.edit("")
        draft.acceptInitial("old file tag")
        assertEquals("", draft.text)
    }
    @Test fun savedInputRemainsEditedAfterRecreation() {
        val draft = DescriptionDraft("old")
        draft.edit("unsaved work")
        val scope = object : SaverScope { override fun canBeSaved(value: Any) = true }
        val saved = with(DescriptionDraft.Saver) { scope.save(draft) }!!
        val restored = DescriptionDraft.Saver.restore(saved)!!
        restored.acceptInitial("late metadata")
        assertEquals("unsaved work", restored.text)
    }
}
