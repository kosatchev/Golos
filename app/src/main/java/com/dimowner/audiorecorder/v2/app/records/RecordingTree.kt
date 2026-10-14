package com.dimowner.audiorecorder.v2.app.records

import com.dimowner.audiorecorder.v2.library.LibraryEntry
import com.dimowner.audiorecorder.v2.library.LibraryFolder

data class RecordingCategory(
    val key: String,
    val rootUri: String?,
    val path: String,
    val records: List<RecordListItem>,
    val children: List<RecordingCategory>,
)

sealed interface RecordingTreeRow {
    val key: String
    val depth: Int

    data class Category(val category: RecordingCategory, override val depth: Int) : RecordingTreeRow {
        override val key = category.key
    }

    data class Recording(val record: RecordListItem, override val depth: Int) : RecordingTreeRow {
        override val key = "record:${record.recordId}"
    }
}

/** Keeps folder identity separate from its label: two roots may have equally named categories. */
fun buildRecordingTree(
    records: List<RecordListItem>,
    folders: List<LibraryFolder>,
    entries: Map<Long, LibraryEntry>,
    includeEmpty: Boolean = true,
    selectedFolder: String? = null,
): List<RecordingCategory> {
    class Node(val root: String?, val path: String) {
        val recordings = mutableListOf<RecordListItem>()
        val children = linkedMapOf<String, Node>()
        fun freeze(): RecordingCategory = RecordingCategory(
            key = if (root == null) "private" else "folder:${root.length}:$root:$path",
            rootUri = root, path = path, records = this.recordings.toList(),
            children = children.values.sortedBy { it.path.lowercase() }.map { it.freeze() },
        )
    }
    val roots = linkedMapOf<String?, Node>()
    fun ensure(root: String?, path: String): Node {
        var node = roots.getOrPut(root) { Node(root, "") }
        var currentPath = ""
        for (name in path.split('/').filter { it.isNotEmpty() }) {
            currentPath = if (currentPath.isEmpty()) name else "$currentPath/$name"
            val childPath = currentPath
            node = node.children.getOrPut(name) { Node(root, childPath) }
        }
        return node
    }
    if (includeEmpty) {
        if (selectedFolder == null || selectedFolder.isEmpty()) ensure(null, "")
        folders.filter { selectedFolder == null || it.uri == selectedFolder }.forEach { ensure(it.rootUri, it.path) }
    }
    val byUri = folders.associateBy { it.uri }
    for (record in records.distinctBy { it.recordId }) {
        val entry = entries[record.recordId]
        val folder = entry?.let { byUri[it.folderUri] }
        // The journal also preserves categories when a removable directory is unavailable.
        ensure(folder?.rootUri ?: entry?.rootUri, folder?.path ?: entry?.folderPath.orEmpty()).recordings += record
    }
    return roots.values.sortedWith(compareBy({ it.root != null }, { it.root.orEmpty() })).map { it.freeze() }
}

fun flattenRecordingTree(
    categories: List<RecordingCategory>,
    collapsed: Set<String>,
): List<RecordingTreeRow> = buildList {
    fun visit(category: RecordingCategory, depth: Int) {
        add(RecordingTreeRow.Category(category, depth))
        if (category.key !in collapsed) {
            category.records.forEach { add(RecordingTreeRow.Recording(it, depth + 1)) }
            category.children.forEach { visit(it, depth + 1) }
        }
    }
    categories.forEach { visit(it, 0) }
}
