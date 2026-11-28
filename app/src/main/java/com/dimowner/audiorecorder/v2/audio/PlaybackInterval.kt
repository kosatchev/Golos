package com.dimowner.audiorecorder.v2.audio

/** Ephemeral playback bounds, keyed to the source. Missing markers mean the file's own edges. */
data class PlaybackInterval(val path: String, val duration: Long, val a: Long? = null,
    val b: Long? = null, val repeat: Boolean = false) {
    init {
        require(path.isNotBlank() && duration > 0)
        require(start >= 0 && end <= duration && start < end)
    }
    val start get() = a ?: 0L
    val end get() = b ?: duration
    val hasMarkers get() = a != null || b != null
    fun marker(time: Long, startMarker: Boolean): PlaybackInterval? {
        val at = time.coerceIn(0, duration)
        return if (startMarker) { if (at < end) copy(a = at) else null }
            else if (at > start) copy(b = at) else null
    }
    /** A tap chooses a side of the cursor, but never crosses the opposite marker. */
    fun markerForTap(time: Long, startMarker: Boolean): PlaybackInterval =
        marker(time, startMarker) ?: requireNotNull(marker(time, !startMarker))
    fun playPosition(position: Long): Long = if (position in start until end) position else start
    fun seekPosition(position: Long): Long = position.coerceIn(start, end)
    fun reset() = copy(a = null, b = null)
}
