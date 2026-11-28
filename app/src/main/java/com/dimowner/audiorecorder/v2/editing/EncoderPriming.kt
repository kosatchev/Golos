package com.dimowner.audiorecorder.v2.editing

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Speech codecs suppress a single impulse. A band-limited probe survives their speech filters. */
internal object EncoderPriming {
    fun probe(rate: Int): ShortArray = ShortArray(rate) { frame ->
        val time = frame.toDouble() / rate
        if (time !in 0.2..0.7) 0 else {
            val t = time - 0.2
            val envelope = sin(PI * t / 0.5)
            val phase = 2 * PI * (280 * t + 620 * t * t)
            (envelope * (sin(phase) + 0.5 * sin(phase * 1.7) + 0.25 * cos(phase * 2.3)) * 10000).toInt().toShort()
        }
    }

    /** Normalized correlation rejects silence and measures delay independently of codec gain. */
    fun delay(reference: ShortArray, decoded: ShortArray, rate: Int, check: () -> Unit = {}): Long {
        require(rate > 0 && reference.size >= rate && decoded.isNotEmpty())
        val start = rate / 5
        val end = rate * 7 / 10
        var referenceEnergy = 0.0
        for (i in start until end) referenceEnergy += reference[i].toDouble() * reference[i]
        var best = Double.NEGATIVE_INFINITY
        var lag = 0
        for (offset in 0..minOf(rate / 4, decoded.size - end)) {
            if (offset % 64 == 0) check()
            var product = 0.0
            var energy = 0.0
            for (i in start until end) {
                val sample = decoded[i + offset].toDouble()
                product += reference[i] * sample
                energy += sample * sample
            }
            val score = if (energy > 0) product / sqrt(referenceEnergy * energy) else 0.0
            if (score > best) { best = score; lag = offset }
        }
        require(best > 0.25) { "Cannot determine encoder priming" }
        return lag.toLong()
    }
}
