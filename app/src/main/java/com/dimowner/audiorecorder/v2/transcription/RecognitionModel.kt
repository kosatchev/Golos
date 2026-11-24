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
        SpeechModel.ID, 120 * 16000);

    companion object {
        val bundled: RecognitionModel
            get() = when (BuildConfig.SPEECH_MODEL) {
                "gigaam" -> GIGAAM
                "parakeet" -> PARAKEET
                else -> error("Unknown bundled recognition model")
            }
    }
}
