package com.dimowner.audiorecorder.v2.transcription

internal class PreparedSpeechChunk(
    private val samples: FloatArray,
    val sampleCount: Int,
    val complete: Boolean,
) {
    // GGUF expects an exact-sized array. TinyASR accepts the original buffer and a count.
    val pcm: FloatArray get() = if (sampleCount == samples.size) samples else samples.copyOf(sampleCount)
}

/** Only Parakeet keeps streaming state across unfinished windows. */
internal fun prepareSpeechChunk(model: RecognitionModel, samples: FloatArray, final: Boolean): PreparedSpeechChunk {
    if (final || model == RecognitionModel.PARAKEET) return PreparedSpeechChunk(samples, samples.size, final)
    return PreparedSpeechChunk(samples, quietChunkBoundary(samples), true)
}
