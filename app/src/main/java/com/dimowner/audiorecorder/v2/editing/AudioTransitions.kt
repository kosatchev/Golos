package com.dimowner.audiorecorder.v2.editing

import kotlin.math.pow

/** Requested times are milliseconds; effective times can be fractional for short selections. */
data class LevelChange(val db: Float = 0f, val mute: Boolean = false, val smooth: Boolean = true, val milliseconds: Int = 10, val compatibleFrames: Boolean = false)
data class CutTransitions(val fadeIn: Boolean = true, val fadeOut: Boolean = true, val milliseconds: Int = 10)
data class JoinTransition(val smooth: Boolean = true, val milliseconds: Int = 10)
fun effectiveTransition(requested: Int, lengthMs: Double): Double {
    require(requested in 0..1000 && lengthMs > 0)
    return minOf(requested.toDouble(), lengthMs / 4)
}
private fun List<AudioSegment>.withCurve(curve: GainEnvelope): List<AudioSegment> {
    var offset = 0.0
    return map { segment ->
        val result = segment.copy(envelopes = segment.envelopes.orEmpty() + curve.shifted(-offset))
        offset += segment.durationUs / 1000.0
        result
    }
}
fun List<AudioSegment>.level(start: Long, end: Long, change: LevelChange): List<AudioSegment> {
    require(change.db.isFinite() && change.db in -24f..24f && change.milliseconds in 0..1000)
    if (change.compatibleFrames) {
        require(change.mute && canCopyPackets)
        val middle = slice(start, end).map { it.copy(packetMute = true) }
        return ((if (start > 0) slice(0, start) else emptyList()) + middle +
            (if (end < timelineDuration) slice(end, timelineDuration) else emptyList())).merged()
    }
    if (!change.mute && (!change.smooth || change.milliseconds == 0)) return amplify(start, end, change.db)
    val middle = slice(start, end)
    val length = middle.timelineUs / 1000.0
    val fade = if (change.smooth) effectiveTransition(change.milliseconds, length) else 0.0
    val factor = if (change.mute) 0.0 else 10.0.pow(change.db / 20.0)
    if (factor == 1.0) return this
    val points = if (fade > 0) listOf(GainPoint(0.0, 1.0), GainPoint(fade, factor), GainPoint(length - fade, factor), GainPoint(length, 1.0))
        else listOf(GainPoint(0.0, factor))
    return ((if (start > 0) slice(0, start) else emptyList()) + middle.withCurve(GainEnvelope(points)) +
        (if (end < timelineDuration) slice(end, timelineDuration) else emptyList())).merged()
}
fun List<AudioSegment>.fadeEdges(options: CutTransitions): List<AudioSegment> {
    val length = timelineUs / 1000.0
    val fade = effectiveTransition(options.milliseconds, length)
    if (fade == 0.0) return this
    var result = this
    if (options.fadeIn) result = result.withCurve(GainEnvelope(listOf(GainPoint(0.0, 0.0), GainPoint(fade, 1.0))))
    if (options.fadeOut) result = result.withCurve(GainEnvelope(listOf(GainPoint(length - fade, 1.0), GainPoint(length, 0.0))))
    return result
}
fun joinOverlapUs(leftUs: Long, rightUs: Long, options: JoinTransition): Long {
    require(options.milliseconds in 0..1000)
    return if (!options.smooth) 0 else minOf(options.milliseconds * 1000L, leftUs / 4, rightUs / 4)
}
fun joinSegments(left: List<AudioSegment>, right: List<AudioSegment>, options: JoinTransition): List<AudioSegment> {
    if (left.isEmpty()) return right.fadeEdges(CutTransitions(options.smooth, false, options.milliseconds))
    if (right.isEmpty()) return left.fadeEdges(CutTransitions(false, options.smooth, options.milliseconds))
    val overlap = joinOverlapUs(left.timelineUs, right.timelineUs, options)
    if (overlap == 0L) return (left + right).merged()
    val a = left.sliceUs(left.timelineUs - overlap, left.timelineUs)
    val b = right.sliceUs(0, overlap)
    val boundaries = sortedSetOf(0L, overlap)
    for (part in listOf(a, b)) { var time = 0L; for (segment in part) { time += segment.durationUs; boundaries += time } }
    val mix = boundaries.toList().zipWithNext().map { (from, until) ->
        val first = a.sliceUs(from, until).single(); val second = b.sliceUs(from, until).single()
        fun voices(segment: AudioSegment, begin: Double, end: Double) = segment.voices().map { voice ->
            voice.copy(envelopes = voice.envelopes.orEmpty() + GainEnvelope(listOf(
                GainPoint(-from / 1000.0, begin), GainPoint((overlap - from) / 1000.0, end))))
        }
        first.copy(gainDb = 0f, envelopes = null, layers = voices(first, 1.0, 0.0) + voices(second, 0.0, 1.0))
    }
    return ((if (left.timelineUs > overlap) left.sliceUs(0, left.timelineUs - overlap) else emptyList()) + mix +
        (if (right.timelineUs > overlap) right.sliceUs(overlap, right.timelineUs) else emptyList())).merged()
}
