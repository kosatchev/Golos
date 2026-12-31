package com.dimowner.audiorecorder.v2.transcription

import kotlin.math.abs

/**
 * GigaAM and TinyASR decode complete utterances. Keep five seconds of look-ahead, and finish a
 * bounded chunk in a quiet gap near 30 seconds. Every PCM sample belongs to exactly
 * one chunk; an uninterrupted/noisy passage uses the quietest 200 ms interval.
 */
internal fun quietChunkBoundary(samples: FloatArray): Int {
    val frameSamples = 160 // 10 ms at the decoder's 16 kHz sample rate.
    val first = 2000 // Do not make chunks shorter than 20 seconds.
    val last = minOf(3500, samples.size / frameSamples - 500)
    if (last <= first + 20) return samples.size
    val target = 3000.coerceIn(first + 10, last - 10)
    val energy = DoubleArray(last - first)
    for (frame in energy.indices) {
        var sum = 0.0
        val offset = (first + frame) * frameSamples
        for (i in offset until offset + frameSamples) sum += samples[i].toDouble() * samples[i]
        energy[frame] = sum / frameSamples
    }
    val threshold = maxOf(1e-8, energy.maxOrNull()!! * 0.01)
    var quietStart = -1
    var boundary = -1
    for (i in 0..energy.size) {
        if (i < energy.size && energy[i] <= threshold) {
            if (quietStart < 0) quietStart = i
        } else if (quietStart >= 0) {
            if (i - quietStart >= 20) {
                val candidate = target.coerceIn(first + quietStart + 10, first + i - 10)
                if (boundary < 0 || abs(candidate - target) < abs(boundary - target)) boundary = candidate
            }
            quietStart = -1
        }
    }
    if (boundary < 0) {
        var sum = energy.take(20).sum()
        var best = Double.POSITIVE_INFINITY
        for (i in 0..energy.size - 20) {
            val candidate = first + i + 10
            if (sum < best || (sum == best && abs(candidate - target) < abs(boundary - target))) {
                best = sum
                boundary = candidate
            }
            if (i + 20 < energy.size) sum += energy[i + 20] - energy[i]
        }
    }
    return boundary * frameSamples
}
