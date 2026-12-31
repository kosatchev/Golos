package com.dimowner.audiorecorder.v2.transcription

import com.dimowner.audiorecorder.BuildConfig

enum class RecognitionModel(
    val displayName: String,
    val file: String,
    val size: Long,
    val sha256: String,
    val id: String,
    val windowSamples: Int,
) {
    GIGAAM(
        "GigaAM v3", "gigaam-v3-e2e-rnnt-Q8_0.gguf", 273724832L,
        "78d63b47723b7f8d78c6113a6ef983b5a86e2a86f6c273e1f5cb6967b1c4467a",
        "gigaam-v3-e2e-rnnt-q8_0:78d63b47723b7f8d78c6113a6ef983b5a86e2a86f6c273e1f5cb6967b1c4467a:pause-windows-v1",
        40 * 16000,
    ),
    PARAKEET("Parakeet Ultra", SpeechModel.FILE, SpeechModel.SIZE, SpeechModel.SHA256,
        SpeechModel.ID, 120 * 16000),
    TINYASR_MEDIUM(
        "TinyASR M · INT8 · RU/EN",
        "en-ru-uk.tzf", 64562949L,
        "5508c0f4e0330acacfa84e96c6cce280487da8aa0e29b43ffb5400dcd9eeaf4f",
        // Keep the original engine ID for saved checkpoints. Transcript.language records the decoder choice.
        "tinyasr-c2e03f26:en-ru-uk-5508c0f4:vad-f6f4407b:ru-beam4-pad500-v1", 40 * 16000,
    );

    val supportsVulkan: Boolean get() = this == GIGAAM || this == PARAKEET
    val supportsLanguageChoice: Boolean get() = this == TINYASR_MEDIUM

    companion object {
        val bundled: RecognitionModel
            get() = when (BuildConfig.SPEECH_MODEL) {
                "gigaam" -> GIGAAM
                "tinyasr-medium" -> TINYASR_MEDIUM
                "parakeet" -> PARAKEET
                else -> error("Unknown bundled recognition model")
            }
    }
}
