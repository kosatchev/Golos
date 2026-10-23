package com.dimowner.audiorecorder.v2.app.records

import android.app.Application
import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilter
import com.dimowner.audiorecorder.v2.data.model.SortOrder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class RecordsQueryStateTest {
    @Test fun everyFilterDimensionAndUnicodeSearchSurviveRestoration() {
        val query = RecordsQuery(SortOrder.DurationLongest,
            RecordsFilter(true, "content://tree/opaque", true, setOf("wav", "m4a"), setOf(8000, 44100), setOf(1), setOf(128000)), "проверка ё")
        assertEquals(query, RecordsQuery.fromBundle(query.toBundle()))
    }
    @Test fun selectionUsesStableIdentityRatherThanStaleItemDetails() {
        val row = RecordListItem(4, "before", "", "", 0, false)
        val selected = RecordSelection().toggle(row)
        assertEquals(listOf(4L), selected.ids)
        assertTrue(selected.toggle(row.copy(name = "after")).records.isEmpty())
    }
}
