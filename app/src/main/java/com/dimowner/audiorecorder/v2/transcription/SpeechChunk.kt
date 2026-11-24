package com.dimowner.audiorecorder.v2.transcription

internal class PreparedSpeechChunk(val pcm: FloatArray, val complete: Boolean)

/** A complete GigaAM utterance can be a prefix of an unfinished recording. */
internal fun prepareSpeechChunk(model: RecognitionModel, samples: FloatArray, final: Boolean): PreparedSpeechChunk {
    if (model != RecognitionModel.GIGAAM || final) return PreparedSpeechChunk(samples, final)
    val end = gigaamChunkBoundary(samples)
    return PreparedSpeechChunk(if (end == samples.size) samples else samples.copyOfRange(0, end), true)
}
