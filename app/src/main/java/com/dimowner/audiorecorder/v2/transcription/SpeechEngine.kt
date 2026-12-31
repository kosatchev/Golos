package com.dimowner.audiorecorder.v2.transcription

import androidx.core.content.edit
import android.content.Context
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** Stable Parakeet identity used by the existing Room schema and saved checkpoints. */
object SpeechModel {
    const val FILE = "parakeet-ultra-Q8_0.gguf"
    const val SIZE = 740363168L
    const val SHA256 = "007a59761e9258779f189df396b50d12b83bb5b79e66df4b955c230d2f2a0a59"
    const val ID = "parakeet-ultra-q8_0:$SHA256:segments-v1"
}

class TranscriptionCancellation {
    val cancelled = AtomicBoolean(false)
    fun check() { if (cancelled.get()) throw CancellationException() }
}

enum class SpeechLanguage(val code: String) {
    AUTO("auto"), RUSSIAN("ru"), ENGLISH("en");

    companion object {
        fun fromCode(code: String?): SpeechLanguage = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

data class SpeechOptions(
    val backend: String = "cpu",
    val threads: Int = 4,
    val language: SpeechLanguage = SpeechLanguage.AUTO,
) {
    companion object {
        fun read(context: Context): SpeechOptions {
            val prefs = context.getSharedPreferences("speech-runtime", Context.MODE_PRIVATE)
            return SpeechOptions(if (prefs.getString("backend", "cpu") == "vulkan") "vulkan" else "cpu",
                prefs.getInt("threads", 4).takeIf { it in listOf(2, 4, 6) } ?: 4,
                if (RecognitionModel.bundled.supportsLanguageChoice)
                    SpeechLanguage.fromCode(prefs.getString("tinyasr_language", null)) else SpeechLanguage.AUTO)
        }
    }
    fun save(context: Context) = context.getSharedPreferences("speech-runtime", Context.MODE_PRIVATE).edit {
        putString("backend", backend); putInt("threads", threads)
        if (RecognitionModel.bundled.supportsLanguageChoice) putString("tinyasr_language", language.code)
    }
}

data class SpeechRuntime(val backend: String, val threads: Int, val reused: Boolean)

interface SpeechEngine {
    fun open(cancellation: TranscriptionCancellation, language: SpeechLanguage = SpeechLanguage.AUTO): SpeechRuntime
    val recognitionLanguage: SpeechLanguage? get() = null
    /** Callback contains cumulative text and committed sample boundary within this PCM buffer. */
    fun transcribe(samples: FloatArray, cancellation: TranscriptionCancellation, final: Boolean, segment: (Int, String) -> Unit): Int
    val supportsTimings: Boolean get() = false
    fun timedTokens(): List<SpeechToken> = emptyList()
    fun timedText(): String? = null
    fun cancel()
    fun close()
}
