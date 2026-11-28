package com.dimowner.audiorecorder.v2.transcription

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Pauses occupy their own cells without changing transcript/search word indices. */
internal data class TranscriptTrackItem(val word: TranscriptWord, val wordIndex: Int?) {
    val isPause get() = wordIndex == null
    val pauseWidthDp get() = ((word.endMs - word.startMs) * 0.024).coerceIn(48.0, 240.0)
}

internal fun transcriptTrackItems(words: List<TranscriptWord>, durationMs: Long): List<TranscriptTrackItem> = buildList {
    var end = 0L
    fun pause(until: Long) {
        if (until - end >= 1000) add(TranscriptTrackItem(TranscriptWord("", end, until), null))
    }
    words.forEachIndexed { index, word ->
        pause(word.startMs)
        add(TranscriptTrackItem(word, index))
        end = maxOf(end, word.endMs)
    }
    pause(durationMs)
}

/** A shared, invertible time/pixel scale. PCHIP preserves order and continuous velocity. */
internal class TranscriptMotion(
    words: List<TranscriptWord>,
    widths: DoubleArray,
    val durationMs: Long,
    paddingPx: Double,
) {
    data class ScrollPosition(val index: Int, val offset: Int, val fraction: Float)
    private val left = DoubleArray(widths.size + 1)
    private val times: DoubleArray
    private val offsets: DoubleArray
    private val slopes: DoubleArray
    val totalWidth get() = left.last()

    fun wordCenter(index: Int): Double = (left[index] + left[index + 1]) / 2

    init {
        require(words.isNotEmpty() && words.size == widths.size && durationMs > 0)
        require(paddingPx.isFinite() && paddingPx >= 0)
        widths.forEachIndexed { i, width ->
            require(width.isFinite() && width > paddingPx)
            left[i + 1] = left[i] + width
        }
        val t = mutableListOf<Double>()
        val x = mutableListOf<Double>()
        var count = 0
        fun knot(time: Long, offset: Double) {
            val at = time.coerceIn(0, durationMs).toDouble().coerceAtLeast(t.lastOrNull() ?: 0.0)
            if (t.lastOrNull() == at) {
                // Simultaneous word edges share the middle of their visual gap.
                x[x.lastIndex] += (offset - x.last()) / ++count
            } else {
                t += at; x += offset; count = 1
            }
        }
        if (words.first().startMs > 0) knot(0, 0.0)
        words.forEachIndexed { i, word ->
            require(word.startMs >= 0 && word.endMs >= word.startMs && word.endMs <= durationMs)
            knot(word.startMs, left[i] + paddingPx / 2)
            knot(word.endMs, left[i + 1] - paddingPx / 2)
        }
        if (t.last() < durationMs) knot(durationMs, left.last())
        // A zero-duration word at the end of a recording still has a usable leading scale.
        if (t.size == 1) { t.add(0, 0.0); x.add(0, 0.0) }
        times = t.toDoubleArray()
        offsets = x.toDoubleArray()
        val h = DoubleArray(t.size - 1) { times[it + 1] - times[it] }
        val d = DoubleArray(h.size) { (offsets[it + 1] - offsets[it]) / h[it] }
        slopes = DoubleArray(t.size)
        if (d.size == 1) { slopes[0] = d[0]; slopes[1] = d[0] }
        else {
            fun end(h0: Double, h1: Double, d0: Double, d1: Double) =
                (((2 * h0 + h1) * d0 - h0 * d1) / (h0 + h1)).coerceIn(min(d0, d1) * 0.25, 3 * d0)
            slopes[0] = end(h[0], h[1], d[0], d[1])
            slopes[slopes.lastIndex] = end(h.last(), h[h.lastIndex - 1], d.last(), d[d.lastIndex - 1])
            for (i in 1 until slopes.lastIndex) {
                val w1 = 2 * h[i] + h[i - 1]
                val w2 = h[i] + 2 * h[i - 1]
                slopes[i] = (w1 + w2) / (w1 / d[i - 1] + w2 / d[i])
            }
        }
    }

    private fun segment(values: DoubleArray, value: Double): Int {
        var low = 0; var high = values.lastIndex
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (values[mid] <= value) low = mid else high = mid - 1
        }
        return low.coerceAtMost(values.lastIndex - 1)
    }

    private fun at(i: Int, time: Double): Double {
        val h = times[i + 1] - times[i]
        val s = ((time - times[i]) / h).coerceIn(0.0, 1.0)
        val s2 = s * s; val s3 = s2 * s
        return (2 * s3 - 3 * s2 + 1) * offsets[i] + (s3 - 2 * s2 + s) * h * slopes[i] +
            (-2 * s3 + 3 * s2) * offsets[i + 1] + (s3 - s2) * h * slopes[i + 1]
    }

    fun offsetAt(timeMs: Double): Double {
        if (timeMs <= times.first()) return offsets.first()
        if (timeMs >= times.last()) return offsets.last()
        return at(segment(times, timeMs), timeMs)
    }

    fun timeAt(offset: Double): Double {
        if (offset <= offsets.first()) return times.first()
        if (offset >= offsets.last()) return times.last()
        val i = segment(offsets, offset)
        var a = times[i]; var b = times[i + 1]
        repeat(40) {
            val mid = (a + b) / 2
            if (at(i, mid) < offset) a = mid else b = mid
        }
        return (a + b) / 2
    }

    fun scrollPosition(offset: Double): ScrollPosition {
        val x = offset.coerceIn(0.0, left.last())
        val index = segment(left, x)
        val local = x - left[index]
        val integer = floor(local).toInt()
        return ScrollPosition(index, integer, (local - integer).toFloat())
    }
}

/** Keep a readable group still, then move it across the central third of the viewport. */
internal class TranscriptReadingViewport(initialOffset: Double, private val maxOffset: Double) {
    private var anchor = initialOffset.coerceIn(0.0, maxOffset)
    fun reset(offset: Double) { anchor = offset.coerceIn(0.0, maxOffset) }
    fun follow(wordCenter: Double?, viewportWidth: Double, pause: Boolean = false): Double {
        if (wordCenter == null || viewportWidth <= 0) return anchor
        if (pause) { anchor = wordCenter.coerceIn(0.0, maxOffset); return anchor }
        val halfZone = viewportWidth / 6
        if (wordCenter > anchor + halfZone) anchor = (wordCenter + halfZone).coerceAtMost(maxOffset)
        else if (wordCenter < anchor - halfZone) anchor = (wordCenter - halfZone).coerceAtLeast(0.0)
        return anchor
    }
}

/** Small player callback corrections settle smoothly; explicit seeks and loops take effect now. */
internal class TranscriptPlaybackClock {
    private var initialized = false
    private var base = 0.0
    private var updatedAt = 0L
    private var playing = false
    private var speed = 1.0
    private var correction = 0.0
    private var correctionMs = 200.0
    private var lastReported = 0L

    fun update(positionMs: Long, isPlaying: Boolean, rate: Float, nowMs: Long, loopEndMs: Long? = null): Boolean {
        require(rate.isFinite() && rate > 0)
        val previous = positionAt(nowMs)
        val looped = loopEndMs != null && previous >= loopEndMs && positionMs < loopEndMs
        val smooth = initialized && playing && isPlaying && !looped && speed == rate.toDouble() &&
            positionMs >= lastReported && abs(previous - positionMs) <= 250
        correction = if (smooth) previous - positionMs else 0.0
        correctionMs = max(200.0, 2 * abs(correction) / rate)
        base = positionMs.toDouble(); updatedAt = nowMs
        playing = isPlaying; speed = rate.toDouble(); lastReported = positionMs; initialized = true
        return smooth
    }

    fun positionAt(nowMs: Long): Double {
        val elapsed = (nowMs - updatedAt).coerceAtLeast(0).toDouble()
        val u = (elapsed / correctionMs).coerceIn(0.0, 1.0)
        val fade = 1 - u * u * (3 - 2 * u)
        return base + (if (playing) elapsed * speed else 0.0) + correction * fade
    }
}
