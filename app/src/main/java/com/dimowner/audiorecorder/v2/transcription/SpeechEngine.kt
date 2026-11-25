package com.dimowner.audiorecorder.v2.transcription

import androidx.core.content.edit
import android.content.Context
import androidx.annotation.Keep
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Singleton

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

data class SpeechOptions(val backend: String = "cpu", val threads: Int = 4) {
    companion object {
        fun read(context: Context): SpeechOptions {
            val prefs = context.getSharedPreferences("speech-runtime", Context.MODE_PRIVATE)
            return SpeechOptions(if (prefs.getString("backend", "cpu") == "vulkan") "vulkan" else "cpu",
                prefs.getInt("threads", 4).takeIf { it in listOf(2, 4, 6) } ?: 4)
        }
    }
    fun save(context: Context) = context.getSharedPreferences("speech-runtime", Context.MODE_PRIVATE).edit {
        putString("backend", backend); putInt("threads", threads)
    }
}

data class SpeechRuntime(val backend: String, val threads: Int, val reused: Boolean)

interface SpeechEngine {
    fun open(cancellation: TranscriptionCancellation): SpeechRuntime
    /** Callback contains cumulative text and committed sample boundary within this PCM buffer. */
    fun transcribe(samples: FloatArray, cancellation: TranscriptionCancellation, final: Boolean, segment: (Int, String) -> Unit): Int
    val supportsTimings: Boolean get() = false
    fun timedTokens(): List<SpeechToken> = emptyList()
    fun timedText(): String? = null
    fun cancel()
    fun close()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SpeechEngineModule {
    @Binds @Singleton abstract fun engine(implementation: LocalSpeechEngine): SpeechEngine
}

@Keep fun interface NativeSegment { fun onSegment(samples: Int, text: ByteArray) }

@Keep
interface SpeechNativeApi {
    fun open(path: String, threads: Int): Long
    fun reset(handle: Long)
    fun abort(handle: Long)
    fun close(handle: Long)
    fun tokenData(handle: Long): ByteArray
    fun backend(handle: Long): String
    fun transcribe(handle: Long, samples: FloatArray, final: Boolean, segment: NativeSegment): Int
}

@Keep object CpuSpeechNative : SpeechNativeApi {
    init { System.loadLibrary("recorder_transcribe") }
    external override fun open(path: String, threads: Int): Long
    external override fun reset(handle: Long)
    external override fun abort(handle: Long)
    external override fun close(handle: Long)
    external override fun tokenData(handle: Long): ByteArray
    external override fun backend(handle: Long): String
    external override fun transcribe(handle: Long, samples: FloatArray, final: Boolean, segment: NativeSegment): Int
}

@Keep object VulkanSpeechNative : SpeechNativeApi {
    init { System.loadLibrary("recorder_transcribe_vulkan") }
    external override fun open(path: String, threads: Int): Long
    external override fun reset(handle: Long)
    external override fun abort(handle: Long)
    external override fun close(handle: Long)
    external override fun tokenData(handle: Long): ByteArray
    external override fun backend(handle: Long): String
    external override fun transcribe(handle: Long, samples: FloatArray, final: Boolean, segment: NativeSegment): Int
}
