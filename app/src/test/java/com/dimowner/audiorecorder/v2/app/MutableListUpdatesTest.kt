package com.dimowner.audiorecorder.v2.app

import androidx.recyclerview.widget.ListUpdateCallback
import com.dimowner.audiorecorder.v2.app.components.MutableListUpdates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MutableListUpdatesTest {
    private data class Row(val id: Int, var title: String)
    private class Updates : ListUpdateCallback {
        var changed = 0
        var inserted = 0
        var removed = 0
        var moved = 0
        override fun onChanged(position: Int, count: Int, payload: Any?) { changed += count }
        override fun onInserted(position: Int, count: Int) { inserted += count }
        override fun onRemoved(position: Int, count: Int) { removed += count }
        override fun onMoved(fromPosition: Int, toPosition: Int) { moved++ }
    }

    @Test fun inPlaceMutationStillRebindsRetainedRow() {
        val row = Row(1, "Before")
        val oldRows = listOf(row)
        row.title = "After"
        val updates = Updates()
        MutableListUpdates.calculate(oldRows, listOf(row)) { a, b -> a.id == b.id }.dispatchUpdatesTo(updates)
        assertEquals(1, updates.changed)
        assertEquals(0, updates.inserted + updates.removed)
    }

    @Test fun replacementReportsStructuralChangesWithoutMutatingInputs() {
        val oldRows = mutableListOf(Row(1, "First"), Row(2, "Second"))
        val newRows = mutableListOf(oldRows[1], Row(3, "Third"))
        val updates = Updates()
        MutableListUpdates.calculate(oldRows, newRows) { a, b -> a.id == b.id }.dispatchUpdatesTo(updates)
        assertEquals(1, updates.inserted)
        assertEquals(1, updates.removed)
        assertEquals(listOf(1, 2), oldRows.map { it.id })
        assertEquals(listOf(2, 3), newRows.map { it.id })
        assertTrue(updates.changed > 0)
    }
}
