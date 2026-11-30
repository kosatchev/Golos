package com.dimowner.audiorecorder.v2.transcription

import androidx.annotation.Keep
import androidx.room.*
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.editing.*
import kotlinx.coroutines.flow.Flow
import kotlin.math.roundToLong

@Keep
data class AudioBookmark(val id: String, val timeMs: Long, val comment: String = "")

@Entity(tableName = "audio_bookmarks", primaryKeys = ["recordId", "id"], foreignKeys = [ForeignKey(
    entity = RecordEntity::class, parentColumns = ["id"], childColumns = ["recordId"], onDelete = ForeignKey.CASCADE)])
data class BookmarkRow(val recordId: Long, val id: String, val timeMs: Long, val comment: String) {
    fun bookmark() = AudioBookmark(id, timeMs, comment)
}

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM audio_bookmarks WHERE recordId = :id ORDER BY timeMs, id")
    fun get(id: Long): List<BookmarkRow>
    @Query("SELECT * FROM audio_bookmarks WHERE recordId = :id ORDER BY timeMs, id")
    fun observe(id: Long): Flow<List<BookmarkRow>>
    @Query("DELETE FROM audio_bookmarks WHERE recordId = :id") fun delete(id: Long)
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun insert(rows: List<BookmarkRow>)
    @Transaction fun replace(id: Long, bookmarks: List<AudioBookmark>) {
        delete(id)
        insert(bookmarks.map { BookmarkRow(id, it.id, it.timeMs, it.comment) })
    }
}

/** Display numbers are derived from this order and never used as an identity. */
fun List<AudioBookmark>.numberedOrder(): List<AudioBookmark> = sortedWith(compareBy<AudioBookmark> { it.timeMs }.thenBy { it.id })

/** Source coordinates remain unchanged until an edit commits; undo restores hidden markers. */
fun List<AudioBookmark>.onTimeline(segments: List<AudioSegment>): List<AudioBookmark> {
    val length = segments.timelineUs
    return mapNotNull { bookmark ->
        val point = bookmark.timeMs * 1000
        var offset = 0L
        var found: Long? = null
        for (segment in segments) {
            for (voice in segment.voices()) {
                val end = voice.sourceStartUs + segment.durationUs
                val at = when {
                    point >= voice.sourceStartUs && point < end -> ((offset + point - voice.sourceStartUs) / 1000.0).roundToLong()
                    bookmark.timeMs == (voice.sourceStartUs / 1000.0).roundToLong() -> (offset / 1000.0).roundToLong()
                    offset + segment.durationUs == length && bookmark.timeMs == (end / 1000.0).roundToLong() -> segments.timelineDuration
                    else -> null
                }
                if (at != null) found = minOf(found ?: at, at.coerceIn(0, segments.timelineDuration))
            }
            offset += segment.durationUs
        }
        found?.let { bookmark.copy(timeMs = it) }
    }.numberedOrder()
}

/** Round both directions at the document's millisecond precision, including fractional cut edges. */
fun bookmarkSourceTime(segments: List<AudioSegment>, timeMs: Long): Long {
    require(segments.isNotEmpty())
    val time = (timeMs.coerceIn(0, segments.timelineDuration) * 1000).coerceAtMost(segments.timelineUs)
    var offset = 0L
    for (segment in segments) {
        if (time < offset + segment.durationUs) return ((segment.voices().first().sourceStartUs + time - offset) / 1000.0).roundToLong()
        offset += segment.durationUs
    }
    val last = segments.last()
    return ((last.voices().first().sourceStartUs + last.durationUs) / 1000.0).roundToLong()
}

class BookmarkAmbiguousException : IllegalArgumentException("Several source voices occupy this timeline point")

/** A new position must identify one source instant, rather than silently picking a crossfade voice. */
fun uniqueBookmarkSourceTime(segments: List<AudioSegment>, timeMs: Long): Long {
    require(segments.isNotEmpty())
    val point = (timeMs.coerceIn(0, segments.timelineDuration) * 1000).coerceAtMost(segments.timelineUs)
    var offset = 0L
    for ((index, segment) in segments.withIndex()) {
        if (point < offset + segment.durationUs || index == segments.lastIndex) {
            val local = (point - offset).coerceIn(0, segment.durationUs)
            val sources = segment.voices().map { ((it.sourceStartUs + local) / 1000.0).roundToLong() }.toSet()
            val source = sources.singleOrNull() ?: throw BookmarkAmbiguousException()
            val projected = listOf(AudioBookmark("position", source)).onTimeline(segments).singleOrNull()?.timeMs
            if (projected != timeMs.coerceIn(0, segments.timelineDuration)) throw BookmarkAmbiguousException()
            return source
        }
        offset += segment.durationUs
    }
    error("Empty source timeline")
}

fun BookmarkBatch.toSourceBookmarks(source: List<AudioBookmark>, segments: List<AudioSegment>): BookmarkBatch {
    val sourceById = source.associateBy { it.id }
    val workingById = source.onTimeline(segments).associateBy { it.id }
    if (expected.any { workingById[it.id] != it }) throw BookmarkChangedException()
    val originals = expected.map { sourceById.getValue(it.id) }
    val sourceTimes = times.mapValues { (id, at) ->
        if (at == workingById.getValue(id).timeMs) sourceById.getValue(id).timeMs else uniqueBookmarkSourceTime(segments, at)
    }
    return copy(expected = originals, times = sourceTimes)
}
