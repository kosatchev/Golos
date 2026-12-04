package com.dimowner.audiorecorder.v2.editing

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Half-open intervals in the working timeline, never source-file coordinates. */
data class PauseRange(val start: Long, val end: Long) {
    init { require(start >= 0 && end > start) }
    val length get() = end - start
}

object PauseRemoval {
    const val MINIMUM_MS = 1000L
    const val RETAIN_MS = 250L
    const val THRESHOLD = 328 // -40 dBFS, all channels must be quiet.
    private const val MAX_CUTS = 2000

    /** Stream PCM16; conservatively round cuts inward so audible samples remain. */
    fun detect(file: File, check: () -> Unit = {}): List<PauseRange> {
        val info = requireNotNull(WaveFile.inspect(file))
        require(info.frameBytes == info.channels * 2)
        require(ByteBuffer.wrap(info.format).order(ByteOrder.LITTLE_ENDIAN).short.toInt() == 1)
        val result = mutableListOf<PauseRange>()
        var quietStart = -1L
        var frame = 0L
        fun finish() {
            if (quietStart >= 0 && (frame - quietStart) * 1000 >= MINIMUM_MS * info.rate) {
                val first = (quietStart * 1000 + info.rate - 1) / info.rate + RETAIN_MS / 2
                val last = frame * 1000 / info.rate - (RETAIN_MS - RETAIN_MS / 2)
                if (last > first) result += PauseRange(first, last)
                require(result.size <= MAX_CUTS) { "Too many pauses" }
            }
            quietStart = -1
        }
        RandomAccessFile(file, "r").use { input ->
            input.seek(info.dataOffset)
            val buffer = ByteArray((64 * 1024 / info.frameBytes).coerceAtLeast(1) * info.frameBytes)
            var remaining = info.dataBytes
            while (remaining > 0) {
                check()
                val count = minOf(remaining, buffer.size.toLong()).toInt()
                input.readFully(buffer, 0, count)
                val pcm = ByteBuffer.wrap(buffer, 0, count).order(ByteOrder.LITTLE_ENDIAN)
                repeat(count / info.frameBytes) {
                    var quiet = true
                    repeat(info.channels) { if (abs(pcm.short.toInt()) > THRESHOLD) quiet = false }
                    if (quiet) { if (quietStart < 0) quietStart = frame } else finish()
                    frame++
                }
                remaining -= count
            }
        }
        finish()
        return result
    }

    /** Recognized tokens take precedence over the amplitude detector, including quiet words. */
    fun protect(cuts: List<PauseRange>, words: List<PauseRange>, check: () -> Unit = {}): List<PauseRange> {
        val protected = mutableListOf<PauseRange>()
        for (word in words.sortedBy { it.start }) {
            check()
            val padded = PauseRange((word.start - 30).coerceAtLeast(0), word.end + 30)
            val previous = protected.lastOrNull()
            if (previous != null && padded.start <= previous.end)
                protected[protected.lastIndex] = PauseRange(previous.start, maxOf(previous.end, padded.end))
            else protected += padded
        }
        val result = mutableListOf<PauseRange>()
        var index = 0
        for (cut in cuts) {
            check()
            var start = cut.start
            while (index < protected.size && protected[index].end <= start) index++
            var next = index
            while (next < protected.size && protected[next].start < cut.end) {
                val word = protected[next++]
                val end = minOf(word.start, cut.end)
                if (end - start >= 100) result += PauseRange(start, end)
                start = maxOf(start, word.end)
                if (start >= cut.end) break
            }
            if (cut.end - start >= 100) result += PauseRange(start, cut.end)
            require(result.size <= MAX_CUTS) { "Too many pauses" }
        }
        return result
    }

    fun positionAfter(position: Long, cuts: List<PauseRange>): Long = position - cuts.sumOf {
        (position - it.start).coerceIn(0, it.length)
    }

    fun remove(segments: List<AudioSegment>, cuts: List<PauseRange>): List<AudioSegment> {
        if (cuts.isEmpty()) return segments
        val result = mutableListOf<AudioSegment>()
        var position = 0L
        for (cut in cuts) {
            require(cut.start >= position && cut.end <= segments.timelineDuration)
            if (cut.start > position) result += segments.slice(position, cut.start)
            position = cut.end
        }
        if (position < segments.timelineDuration) result += segments.slice(position, segments.timelineDuration)
        require(result.isNotEmpty())
        return result.merged()
    }
}
