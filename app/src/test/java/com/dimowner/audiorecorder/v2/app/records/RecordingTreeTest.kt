package com.dimowner.audiorecorder.v2.app.records

import com.dimowner.audiorecorder.v2.library.LibraryEntry
import com.dimowner.audiorecorder.v2.library.LibraryFolder
import org.junit.Assert.*
import org.junit.Test

class RecordingTreeTest {
    private fun record(id: Long) = RecordListItem(id, "Recording $id", "", "0:01", id, false)
    private fun entry(id: Long, root: String, path: String, uri: String = "$root/$path") =
        LibraryEntry(id, root, uri, path, state = LibraryEntry.READY)

    @Test fun sameNamedCategoriesInDifferentRootsKeepTheirOwnRecordings() {
        val entries = mapOf(1L to entry(1, "root-a", "Work"), 2L to entry(2, "root-b", "Work"))
        val tree = buildRecordingTree(listOf(record(1), record(2), record(3)), emptyList(), entries)
        assertEquals(listOf(3L), tree.first { it.rootUri == null }.records.map { it.recordId })
        val a = tree.first { it.rootUri == "root-a" }.children.single()
        val b = tree.first { it.rootUri == "root-b" }.children.single()
        assertEquals(listOf(1L), a.records.map { it.recordId })
        assertEquals(listOf(2L), b.records.map { it.recordId })
        assertNotEquals(a.key, b.key)
    }

    @Test fun unavailableDirectoryRetainsNestedCategoryHierarchy() {
        val tree = buildRecordingTree(listOf(record(1)), emptyList(),
            mapOf(1L to entry(1, "missing-sd", "Work/Meetings")), includeEmpty = false)
        val rows = flattenRecordingTree(tree, emptySet())
        assertEquals(listOf(0, 1, 2, 3), rows.map { it.depth })
        assertEquals("Work/Meetings", (rows[2] as RecordingTreeRow.Category).category.path)
        assertEquals(1L, (rows[3] as RecordingTreeRow.Recording).record.recordId)
    }

    @Test fun collapsingCategoryHidesItsRecordingsAndNestedCategoriesOnly() {
        val tree = buildRecordingTree(listOf(record(1), record(2)), emptyList(),
            mapOf(1L to entry(1, "a", "Work/Nested"), 2L to entry(2, "b", "Other")), includeEmpty = false)
        val rows = flattenRecordingTree(tree, setOf(tree.first { it.rootUri == "a" }.key))
        assertEquals(listOf(2L), rows.filterIsInstance<RecordingTreeRow.Recording>().map { it.record.recordId })
        assertEquals(1, rows.filterIsInstance<RecordingTreeRow.Category>().count { it.category.rootUri == "a" })
    }

    @Test fun searchResultsKeepTheirAncestorsWithoutUnrelatedEmptyCategories() {
        val folders = listOf(LibraryFolder("a", "a/work", "Work", 1), LibraryFolder("b", "b/empty", "Empty", 1))
        val tree = buildRecordingTree(listOf(record(1)), folders,
            mapOf(1L to entry(1, "a", "Work", "a/work")), includeEmpty = false)
        assertEquals(1, tree.size)
        assertEquals("a", tree.single().rootUri)
        assertEquals("Work", tree.single().children.single().path)
    }

    @Test fun emptySelectedFolderIsVisibleWithItsAncestors() {
        val folders = listOf(LibraryFolder("a", "nested", "Work/Empty", 2), LibraryFolder("b", "other", "Other", 1))
        val tree = buildRecordingTree(emptyList(), folders, emptyMap(), selectedFolder = "nested")
        assertEquals(listOf("", "Work", "Work/Empty"),
            flattenRecordingTree(tree, emptySet()).filterIsInstance<RecordingTreeRow.Category>().map { it.category.path })
    }

    @Test fun pagedRecordOrderIsPreservedAndDuplicateIdsDoNotCreateDuplicateRows() {
        val tree = buildRecordingTree(listOf(record(3), record(1), record(3), record(2)), emptyList(), emptyMap())
        assertEquals(listOf(3L, 1L, 2L),
            flattenRecordingTree(tree, emptySet()).filterIsInstance<RecordingTreeRow.Recording>().map { it.record.recordId })
    }
}
