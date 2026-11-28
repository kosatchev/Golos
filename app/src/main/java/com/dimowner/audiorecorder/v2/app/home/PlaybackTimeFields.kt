package com.dimowner.audiorecorder.v2.app.home

internal fun playbackTimeFields(position: Long, duration: Long, showMillis: Boolean = true): List<String> {
    val value = position.coerceIn(0, duration.coerceAtLeast(0))
    val fields = listOf((value / 60_000 % 60).toString().padStart(2, '0'),
        (value / 1000 % 60).toString().padStart(2, '0'), (value % 1000).toString().padStart(3, '0'))
    val visible = if (showMillis) fields else fields.dropLast(1)
    return if (duration >= 3_600_000) listOf((value / 3_600_000).toString().padStart(2, '0')) + visible else visible
}

internal fun numericPlaybackTimeField(text: String, digits: Int): String =
    text.filter { it in '0'..'9' }.take(digits)

/** Milliseconds are an integer field: 5 means .005, rather than .500. */
internal fun parsePlaybackTimeFields(fields: List<String>, duration: Long, showMillis: Boolean = true): Long? {
    if (!showMillis) {
        if (fields.size != if (duration >= 3_600_000) 3 else 2) return null
        return parsePlaybackTimeFields(fields + "000", duration)
    }
    if (duration < 0 || fields.size !in 3..4 || fields.any { it.isEmpty() || it.any { digit -> digit !in '0'..'9' } }) return null
    val parts = fields.takeLast(3)
    if (parts[0].length > 2 || parts[1].length > 2 || parts[2].length > 3) return null
    val hours = if (fields.size == 4) fields.first().toLongOrNull() ?: return null else 0L
    if (hours > duration / 3_600_000) return null
    val minutes = parts[0].toInt()
    val seconds = parts[1].toInt()
    val millis = parts[2].toInt()
    if (minutes > 59 || seconds > 59 || millis > 999) return null
    val base = hours * 3_600_000
    val rest = minutes * 60_000L + seconds * 1000 + millis
    return if (rest <= duration - base) base + rest else null
}
