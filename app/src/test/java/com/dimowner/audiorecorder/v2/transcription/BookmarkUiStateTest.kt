package com.dimowner.audiorecorder.v2.transcription

import org.junit.Assert.*
import org.junit.Test

class BookmarkUiStateTest {
    @Test fun thePreviousFiveFieldDialogStateRemainsReadable() {
        val restored = BookmarkUiState.Saver.restore(listOf(true, "old-id", 123L, "manual", false))!!
        assertTrue(restored.listOpen)
        assertEquals(AudioBookmark("old-id", 123, "manual"), restored.draft)
        assertTrue(restored.selectedIds.isEmpty()); assertNull(restored.groupIds)
    }
    @Test fun choosingByIdentityAndClosingCannotRetainASelectionForAnotherFile() {
        val state = BookmarkUiState(initialList = true)
        state.group(listOf(AudioBookmark("one", 100), AudioBookmark("two", 100)))
        state.toggle("one"); state.toggle("two"); state.toggle("one")
        assertEquals(setOf("two"), state.selectedIds)
        state.close()
        assertFalse(state.listOpen); assertNull(state.groupIds); assertTrue(state.selectedIds.isEmpty())
    }
}
