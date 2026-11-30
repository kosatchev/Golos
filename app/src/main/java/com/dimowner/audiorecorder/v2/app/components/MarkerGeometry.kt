package com.dimowner.audiorecorder.v2.app.components

import kotlin.math.abs
import kotlin.math.roundToLong

internal data class MarkerRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom
    fun distanceX(x: Float) = when { x < left -> left - x; x > right -> x - right; else -> 0f }
}
internal enum class MarkerKind { START, END, BOOKMARK }
internal data class MarkerHandle(val kind: MarkerKind, val rect: MarkerRect, val touch: MarkerRect,
    val x: Float, val bookmark: BookmarkMarker? = null)

internal fun boundaryRect(width: Float, height: Float, x: Float, density: Float,
    tagWidth: Float, tagHeight: Float, start: Boolean): MarkerRect {
    val w = tagWidth.coerceAtMost(width).coerceAtLeast(0f)
    val left = (if (start) x - w else x).coerceIn(0f, (width - w).coerceAtLeast(0f))
    val bottom = height - 8 * density
    return MarkerRect(left, bottom - tagHeight, left + w, bottom)
}

internal fun markerHandles(markers: List<BookmarkMarker>, width: Float, height: Float, density: Float,
    startX: Float?, endX: Float?, tagWidth: Float = 24 * density, tagHeight: Float = 20 * density, labelWidth: (String) -> Float = { it.length * 6 * density }): List<MarkerHandle> {
    if (width <= 0 || height <= 0) return emptyList()
    val top = minOf(28 * density, height * 0.2f)
    val bandEnd = top + (height - top - 8 * density).coerceAtLeast(0f) / 4
    val flagHeight = minOf(24 * density, (bandEnd - top).coerceAtLeast(1f))
    val twoRows = bandEnd - top >= 2 * flagHeight + 2 * density
    val result = markers.mapIndexed { index, marker ->
        val y = top + if (twoRows) (index % 2) * (flagHeight + 2 * density) else 0f
        val w = maxOf(24 * density, labelWidth(marker.label) + 12 * density).coerceAtMost(width)
        val left = (marker.x - w / 2).coerceIn(0f, (width - w).coerceAtLeast(0f))
        val rect = MarkerRect(left, y, minOf(width, left + w), y + flagHeight)
        MarkerHandle(MarkerKind.BOOKMARK, rect, MarkerRect((left - 8 * density).coerceAtLeast(0f), top,
            (left + w + 8 * density).coerceAtMost(width), bandEnd), marker.x, marker)
    }.toMutableList()
    fun boundary(x: Float?, start: Boolean) {
        if (x == null || x !in 0f..width) return
        val rect = boundaryRect(width, height, x, density, tagWidth, tagHeight, start)
        result += MarkerHandle(if (start) MarkerKind.START else MarkerKind.END, rect,
            MarkerRect((rect.left - 8 * density).coerceAtLeast(0f), maxOf(bandEnd, height * 0.75f),
                (rect.right + 8 * density).coerceAtMost(width), height), x)
    }
    boundary(startX, true); boundary(endX, false)
    val ai = result.indexOfFirst { it.kind == MarkerKind.START }
    val bi = result.indexOfFirst { it.kind == MarkerKind.END }
    if (ai >= 0 && bi >= 0) {
        val a = result[ai]; val b = result[bi]
        if (a.rect.right > b.rect.left && b.rect.right > a.rect.left) {
            val aw = a.rect.right - a.rect.left; val bw = b.rect.right - b.rect.left
            val gap = 2 * density
            fun placed(handle: MarkerHandle, rect: MarkerRect) = handle.copy(rect = rect, touch = MarkerRect(
                (rect.left - 8 * density).coerceAtLeast(0f), minOf(handle.touch.top, rect.top),
                (rect.right + 8 * density).coerceAtMost(width), height))
            if (aw + bw + gap <= width) {
                var al = a.rect.left
                var bl = maxOf(b.rect.left, al + aw + gap)
                if (bl + bw > width) { bl = width - bw; al = minOf(al, bl - gap - aw) }
                result[ai] = placed(a, a.rect.copy(left = al, right = al + aw))
                result[bi] = placed(b, b.rect.copy(left = bl, right = bl + bw))
            } else {
                val bottom = height - 8 * density
                val h = minOf(tagHeight, ((height * 0.25f - 8 * density - gap) / 2).coerceAtLeast(density))
                val ar = a.rect.copy(top = bottom - 2 * h - gap, bottom = bottom - h - gap)
                val br = b.rect.copy(top = bottom - h, bottom = bottom)
                val split = (ar.bottom + br.top) / 2
                result[ai] = placed(a, ar).let { it.copy(touch = it.touch.copy(bottom = split)) }
                result[bi] = placed(b, br).let { it.copy(touch = it.touch.copy(top = split)) }
            }
        }
    }
    return result
}

/** Direct glyph hits beat padding. A focused (last) handle resolves exact overlap. */
internal fun markerAt(handles: List<MarkerHandle>, x: Float, y: Float): MarkerHandle? =
    handles.asReversed().firstOrNull { it.rect.contains(x, y) }
        ?: handles.asReversed().filter { it.touch.contains(x, y) }.minByOrNull { it.rect.distanceX(x) }

/** Raw finger trajectory stays separate from the snapped value; leaving the magnet never accumulates drift. */
internal class BookmarkSnap(private val anchor: Long, millisecondsPerPx: Double, density: Float) {
    private val enter = minOf(500.0, millisecondsPerPx * 12 * density)
    private val exit = minOf(800.0, millisecondsPerPx * 20 * density)
    var snapped = false
        private set
    fun at(raw: Double): Long {
        val distance = abs(raw - anchor)
        snapped = if (snapped) distance <= exit else distance <= enter
        return if (snapped) anchor else raw.roundToLong()
    }
}
