package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

private const val VAD_FILE = "silero_vad.onnx"

@Module
@InstallIn(SingletonComponent::class)
abstract class SpeechEngineModule {
    @Binds @Singleton abstract fun engine(implementation: TinyAsrEngine): SpeechEngine
}

/** Only the queue worker may create or release a native model or file. */
class TinyAsrEngine @Inject constructor(@ApplicationContext private val context: Context) : SpeechEngine {
    private val directory = File(context.noBackupFilesDir, "speech-models")
    private val model = RecognitionModel.bundled
    private val asr = BundledSpeechModel(directory, model)
    private val vad = BundledSpeechModel(directory, SpeechAsset(VAD_FILE, 2204103L,
        "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"))
    private var handle = 0L
    private var threads = 0
    @Volatile private var active: TranscriptionCancellation? = null
    private var tokens = emptyList<SpeechToken>()
    private var text: String? = null

    override val supportsTimings = true
    override var recognitionLanguage = SpeechLanguage.AUTO
        private set
    override fun timedTokens() = tokens
    override fun timedText() = text

    override fun open(cancellation: TranscriptionCancellation, language: SpeechLanguage): SpeechRuntime {
        cancellation.check()
        // A warm model can serve the next recording, but its language belongs to this job only.
        recognitionLanguage = if (model.supportsLanguageChoice) language else SpeechLanguage.RUSSIAN
        val requested = SpeechOptions.read(context).threads
        if (handle != 0L && requested == threads) return SpeechRuntime("cpu", threads, true)
        close()
        val path = asr.install(context.assets, cancellation::check).absolutePath
        val vadPath = vad.install(context.assets, cancellation::check).absolutePath
        cancellation.check()
        handle = TinyAsrNative.open(path, vadPath, requested)
        threads = requested
        cancellation.check()
        return SpeechRuntime("cpu", threads, false)
    }

    override fun transcribe(samples: FloatArray, cancellation: TranscriptionCancellation, final: Boolean,
        segment: (Int, String) -> Unit): Int {
        check(handle != 0L)
        active = cancellation
        try {
            tokens = emptyList()
            text = null
            cancellation.check()
            val count = prepareSpeechChunk(model, samples, final).sampleCount
            if (recognitionLanguage == SpeechLanguage.AUTO) {
                // Load the small detector directly from the signed APK, without another file on disk.
                fun bytes(name: String) = context.assets.open("models/$name").use { it.readBytes() }
                val lid = bytes("tinylid.bin")
                val detector = bytes(VAD_FILE)
                cancellation.check()
                recognitionLanguage = SpeechLanguage.fromCode(TinyAsrNative.detect(lid, detector, threads, samples, count))
                cancellation.check()
            }
            // TinyLID may miss a very short utterance. Still decode it, and retry detection after silence.
            val language = if (recognitionLanguage == SpeechLanguage.AUTO) SpeechLanguage.RUSSIAN else recognitionLanguage
            val words = TinyAsrDecoder(handle, language).decode(samples, count, cancellation)
            val recognized = words.joinToString("") { it.text }.trim()
            cancellation.check()
            if (recognized.isNotBlank()) recognitionLanguage = language
            segment(count, recognized)
            tokens = words
            text = recognized
            return count
        } finally {
            active = null
        }
    }

    override fun cancel() {
        active?.cancelled?.set(true)
    }

    override fun close() {
        if (handle != 0L) TinyAsrNative.close(handle)
        handle = 0L
        tokens = emptyList()
        text = null
    }
}
