package com.dimowner.audiorecorder.v2.editing

import com.google.gson.Gson
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.pow
import kotlin.math.roundToLong

data class GainPoint(val time: Double, val value: Double)
/** Piecewise linear gain. Constant outside the first/last point; times are local milliseconds. */
data class GainEnvelope(val points: List<GainPoint>) {
    fun at(time: Double): Double {
        if (time <= points.first().time) return points.first().value
        for (i in 1 until points.size) {
            val a = points[i - 1]; val b = points[i]
            if (time < b.time) return a.value + (b.value - a.value) * (time - a.time) / (b.time - a.time)
        }
        return points.last().value
    }
    fun shifted(ms: Double) = copy(points = points.map { it.copy(time = it.time + ms) })
}
data class AudioLayer(val sourceStartUs: Long, val gainDb: Float = 0f, val envelopes: List<GainEnvelope>? = null)

/** Legacy millisecond source bounds remain readable. Fractional edits use optional microsecond bounds. */
data class AudioSegment(val start: Long, val end: Long, val gainDb: Float = 0f,
    val envelopes: List<GainEnvelope>? = null, val layers: List<AudioLayer>? = null,
    val sourceStartUs: Long? = null, val sourceEndUs: Long? = null, val packetMute: Boolean = false) {
    val firstUs get() = sourceStartUs ?: start * 1000
    val lastUs get() = sourceEndUs ?: end * 1000
    val durationUs get() = lastUs - firstUs
    val duration get() = (durationUs / 1000.0).roundToLong()
    val gain get() = 10.0.pow(gainDb / 20.0)
    fun displayGain(ms: Double): Float = if (packetMute) 0f else (gain * envelopes.orEmpty().fold(1.0) { value, envelope -> value * envelope.at(ms) }).toFloat()
    fun voices(): List<AudioLayer> {
        val voices = if (layers.isNullOrEmpty()) listOf(AudioLayer(firstUs, gainDb, envelopes)) else
            layers.map { it.copy(gainDb = it.gainDb + gainDb, envelopes = it.envelopes.orEmpty() + envelopes.orEmpty()) }
        return if (!packetMute) voices else voices.map { it.copy(envelopes = it.envelopes.orEmpty() + GainEnvelope(listOf(GainPoint(0.0, 0.0)))) }
    }
    fun portion(fromUs: Long, untilUs: Long): AudioSegment {
        require(fromUs >= 0 && fromUs < untilUs && untilUs <= durationUs)
        val a = firstUs + fromUs; val b = firstUs + untilUs
        return copy(start = a / 1000, end = (b + 999) / 1000,
            sourceStartUs = a.takeIf { it % 1000 != 0L }, sourceEndUs = b.takeIf { it % 1000 != 0L },
            envelopes = envelopes?.map { it.shifted(-fromUs / 1000.0) },
            layers = layers?.map { layer -> layer.copy(sourceStartUs = layer.sourceStartUs + fromUs,
                envelopes = layer.envelopes?.map { it.shifted(-fromUs / 1000.0) }) })
    }
}

fun List<AudioSegment>.validateSegments(sourceDuration: Long): List<AudioSegment> = apply {
    require(isNotEmpty() && size <= 2048 && sourceDuration in 1..Long.MAX_VALUE / 1000)
    fun curves(envelopes: List<GainEnvelope>?) {
        require(envelopes.orEmpty().size <= 128)
        for (curve in envelopes.orEmpty()) {
            require(curve.points.size in 1..8)
            var previous = Double.NEGATIVE_INFINITY
            for (point in curve.points) {
                require(point.time.isFinite() && point.time > previous && point.value.isFinite() && point.value in 0.0..1000.0)
                previous = point.time
            }
        }
    }
    var previous = 0L
    for (segment in this) {
        require(segment.firstUs >= previous && segment.lastUs > segment.firstUs && segment.lastUs <= sourceDuration * 1000)
        require(segment.gainDb.isFinite() && segment.gainDb in -120f..120f)
        curves(segment.envelopes)
        require(segment.layers.orEmpty().size <= 32)
        for (voice in segment.layers.orEmpty()) {
            require(voice.sourceStartUs >= 0 && voice.sourceStartUs + segment.durationUs <= sourceDuration * 1000)
            require(voice.gainDb.isFinite() && voice.gainDb in -120f..120f)
            curves(voice.envelopes)
        }
        previous = segment.lastUs
    }
    require(timelineUs > 0)
}
val List<AudioSegment>.timelineUs get() = sumOf { it.durationUs }
val List<AudioSegment>.timelineDuration get() = (timelineUs / 1000.0).roundToLong().coerceAtLeast(1)
val List<AudioSegment>.needsPcm get() = size > 1 || any { it.gainDb != 0f || !it.envelopes.isNullOrEmpty() ||
    it.packetMute || !it.layers.isNullOrEmpty() || it.sourceStartUs != null || it.sourceEndUs != null }

/** Only source packets and generated silence; no gain curves or mixing. */
val List<AudioSegment>.canCopyPackets get() = all { it.gainDb == 0f && it.envelopes.isNullOrEmpty() && it.layers.isNullOrEmpty() }
val List<AudioSegment>.hasPacketMute get() = any { it.packetMute }

fun List<AudioSegment>.sliceUs(start: Long, end: Long): List<AudioSegment> {
    require(start >= 0 && start < end && end <= timelineUs)
    var offset = 0L
    return mapNotNull { segment ->
        val from = maxOf(start, offset); val until = minOf(end, offset + segment.durationUs)
        val result = if (from < until) segment.portion(from - offset, until - offset) else null
        offset += segment.durationUs
        result
    }.merged()
}
fun List<AudioSegment>.slice(start: Long, end: Long): List<AudioSegment> {
    require(start >= 0 && start < end && end <= timelineDuration)
    return sliceUs((start * 1000).coerceAtMost(timelineUs - 1), if (end == timelineDuration) timelineUs else minOf(end * 1000, timelineUs))
}
fun List<AudioSegment>.merged(): List<AudioSegment> {
    val result = mutableListOf<AudioSegment>()
    for (segment in this) {
        val previous = result.lastOrNull()
        if (previous != null && previous.lastUs == segment.firstUs && previous.gainDb == segment.gainDb && previous.packetMute == segment.packetMute &&
            previous.envelopes.isNullOrEmpty() && segment.envelopes.isNullOrEmpty() &&
            previous.layers.isNullOrEmpty() && segment.layers.isNullOrEmpty()) {
            result[result.lastIndex] = previous.copy(end = segment.end, sourceEndUs = segment.sourceEndUs)
        } else result += segment
    }
    return result
}
fun List<AudioSegment>.remove(start: Long, end: Long): List<AudioSegment> {
    require(start >= 0 && start < end && end <= timelineDuration && end - start < timelineDuration)
    return ((if (start > 0) slice(0, start) else emptyList()) +
        (if (end < timelineDuration) slice(end, timelineDuration) else emptyList())).merged()
}
fun List<AudioSegment>.amplify(start: Long, end: Long, db: Float): List<AudioSegment> {
    require(db.isFinite() && db in -24f..24f)
    val middle = slice(start, end).map { it.copy(gainDb = (it.gainDb + db).coerceIn(-60f, 60f)) }
    return ((if (start > 0) slice(0, start) else emptyList()) + middle +
        (if (end < timelineDuration) slice(end, timelineDuration) else emptyList())).merged()
}
fun List<AudioSegment>.sourcePosition(position: Long): Long {
    var offset = 0L
    val time = position * 1000
    for (segment in this) {
        if (time < offset + segment.durationUs) return (segment.firstUs + (time - offset).coerceAtLeast(0)) / 1000
        offset += segment.durationUs
    }
    return last().end
}
object AudioSegments {
    private const val COMPRESSED = "golos-segments-gzip-v1:"
    private const val MAX_ENCODED = 256 * 1024
    private const val MAX_JSON = 8 * 1024 * 1024

    /** SavedState and service intents both travel through Binder. Keep their plans compact. */
    fun encode(segments: List<AudioSegment>): String {
        val json = Gson().toJson(segments)
        require(json.length <= MAX_JSON) { "Audio edit plan is too large" }
        val encoded = if (json.length <= 32 * 1024) json else {
            val output = ByteArrayOutputStream()
            GZIPOutputStream(output).bufferedWriter(Charsets.UTF_8).use { it.write(json) }
            COMPRESSED + Base64.getEncoder().encodeToString(output.toByteArray())
        }
        require(encoded.length <= MAX_ENCODED) { "Audio edit plan is too large" }
        return encoded
    }

    fun decode(encoded: String, duration: Long): List<AudioSegment> {
        // Read old JSON drafts too, including the oversized drafts written before compression.
        require(encoded.length <= MAX_JSON)
        val json = if (!encoded.startsWith(COMPRESSED)) encoded else {
            require(encoded.length <= MAX_ENCODED)
            val bytes = Base64.getDecoder().decode(encoded.substring(COMPRESSED.length))
            GZIPInputStream(bytes.inputStream()).bufferedReader(Charsets.UTF_8).use { input ->
                val output = StringBuilder()
                val buffer = CharArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.length + count <= MAX_JSON) { "Audio edit plan is too large" }
                    output.append(buffer, 0, count)
                }
                output.toString()
            }
        }
        return Gson().fromJson(json, Array<AudioSegment>::class.java).toList().validateSegments(duration)
    }
}
