package com.dimowner.audiorecorder.v2.transcription

/** Bounded look-ahead. Native processing retains its last pause segment until more audio arrives. */
internal class SpeechWindowBuffer(startSample: Long, private val windowSamples: Int = 120 * 16000,
    private val process: (FloatArray, Long, Boolean) -> Int) {
    private var start = startSample
    private var carry = FloatArray(0)

    fun accept(samples: FloatArray, offset: Long) {
        val next = start + carry.size
        if (offset + samples.size <= next) return
        require(offset <= next) { "Gap in decoded audio" }
        val skip = (next - offset).toInt()
        carry += samples.copyOfRange(skip, samples.size)
        while (carry.size >= windowSamples) consume(final = false)
    }

    fun finish() { if (carry.isNotEmpty()) consume(final = true) }

    private fun consume(final: Boolean) {
        val count = process(carry, start, final)
        require(count in 1..carry.size && (!final || count == carry.size)) { "Invalid native window boundary" }
        start += count
        carry = carry.copyOfRange(count, carry.size)
    }
}
