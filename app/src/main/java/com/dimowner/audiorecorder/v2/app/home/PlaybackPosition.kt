package com.dimowner.audiorecorder.v2.app.home

import java.util.Locale

fun formatPlaybackPosition(millis: Long, showHours: Boolean = millis >= 3_600_000): String {
    val value = millis.coerceAtLeast(0)
    val rest = String.format(Locale.ROOT, "%02d:%02d.%03d", value / 60_000 % 60, value / 1000 % 60, value % 1000)
    return if (showHours) String.format(Locale.ROOT, "%02d:", value / 3_600_000) + rest else rest
}

fun parsePlaybackPosition(text: String, duration: Long): Long? {
    val match = Regex("^(?:(\\d+):)?(\\d{1,2}):(\\d{1,2})(?:[.,](\\d{1,3}))?$").matchEntire(text.trim()) ?: return null
    val (h, m, s, fraction) = match.destructured
    val hours = if (h.isEmpty()) 0 else h.toLongOrNull() ?: return null
    val minutes = m.toInt(); val seconds = s.toInt()
    if (hours > duration.coerceAtLeast(0) / 3_600_000 || minutes > 59 || seconds > 59) return null
    val value = hours * 3_600_000 + minutes * 60_000 + seconds * 1000 + fraction.padEnd(3, '0').toInt()
    return value.takeIf { it in 0..duration }
}
