package com.dimowner.audiorecorder.v2.transcription

class BookmarkChangedException : IllegalStateException("Bookmarks or transcript changed; prepare the operation again")

data class BookmarkBatch(
    val expected: List<AudioBookmark>,
    val comments: Map<String, String> = emptyMap(),
    val times: Map<String, Long> = emptyMap(),
    val deleteIds: Set<String> = emptySet(),
    val textRevision: String? = null,
    val skipped: Int = 0,
) {
    init {
        val ids = expected.map { it.id }.toSet()
        require(ids.size == expected.size)
        require((comments.keys + times.keys + deleteIds).all { it in ids })
        require(comments.values.all { it.length <= 4000 })
        require(times.values.all { it >= 0 })
    }
    fun applyTo(current: List<AudioBookmark>): List<AudioBookmark> {
        val fresh = current.associateBy { it.id }
        if (expected.any { fresh[it.id] != it }) throw BookmarkChangedException()
        return current.filterNot { it.id in deleteIds }.map {
            it.copy(comment = comments[it.id] ?: it.comment, timeMs = times[it.id] ?: it.timeMs)
        }.numberedOrder()
    }
    val overwriteCount get() = expected.count { it.comment.isNotBlank() && it.id in comments }
}

data class BookmarkWriteResult(val changed: Int, val skipped: Int = 0, val documentPending: Boolean = false)

fun automaticBookmarkBatch(current: List<AudioBookmark>, index: BookmarkCaptionIndex, revision: String,
    ids: Set<String>? = null, workingTimes: Map<String, Long> = emptyMap()): BookmarkBatch {
    val scope = current.filter { ids == null || it.id in ids }
    val suggested = scope.mapNotNull { bookmark -> index.caption(workingTimes[bookmark.id] ?: bookmark.timeMs)?.let { bookmark.id to it } }.toMap()
    val blanks = scope.filter { it.comment.isBlank() && it.id in suggested }
    val targets = if (blanks.isNotEmpty()) blanks else scope.filter { it.id in suggested }
    return BookmarkBatch(targets, comments = targets.associate { it.id to suggested.getValue(it.id) }, textRevision = revision,
        skipped = scope.count { it.id !in suggested })
}
