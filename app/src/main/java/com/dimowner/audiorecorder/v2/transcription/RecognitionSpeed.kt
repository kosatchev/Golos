package com.dimowner.audiorecorder.v2.transcription

import java.text.NumberFormat
import java.util.Locale

data class RecognitionSpeed(val recordId: Long, val realtimeMultiplier: Double?)

internal data class TranscriptionNotificationState(val progress: Float?, val speed: Double?)

internal fun transcriptionNotificationState(
    rows: Map<Long, TranscriptStatus>, speed: RecognitionSpeed?,
): TranscriptionNotificationState? {
    val active = rows.values.filter { it.active }
    if (active.isEmpty()) return null
    val preparing = active.all { it.phase.endsWith("preparing") }
    val currentSpeed = speed?.takeIf {
        rows[it.recordId]?.let { row -> row.state == Transcript.RUNNING && row.phase.endsWith("recognizing") } == true
    }?.realtimeMultiplier
    return TranscriptionNotificationState(if (preparing) null else aggregateProgress(rows.values), currentSpeed)
}

/** Only committed chunks from this run count; loading and resumed checkpoints do not. */
internal class RecognitionSpeedMeter(
    completedSamples: Long,
    private val nanoTime: () -> Long,
) {
    private val initialSamples = completedSamples
    private var chunkStarted: Long? = null
    private var elapsedNanos = 0L

    fun beginChunk() { chunkStarted = nanoTime() }

    fun checkpoint(completedSamples: Long): Double? {
        val started = chunkStarted ?: return null
        elapsedNanos += (nanoTime() - started).coerceAtLeast(0)
        chunkStarted = null
        val samples = completedSamples - initialSamples
        if (samples <= 0 || elapsedNanos <= 0) return null
        return (samples / 16_000.0) / (elapsedNanos / 1_000_000_000.0)
    }
}

internal fun formatRecognitionSpeed(value: Double?, locale: Locale): String {
    if (value == null || !value.isFinite() || value <= 0) return "—"
    val format = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
        isGroupingUsed = false
    }
    return if (value < 0.1) "<${format.format(0.1)}×" else "${format.format(value)}×"
}
