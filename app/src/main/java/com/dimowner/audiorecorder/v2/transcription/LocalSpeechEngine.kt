package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject

/** Model ownership is confined to the serialized queue. Cancellation never frees an active run. */
class LocalSpeechEngine @Inject constructor(@ApplicationContext private val context: Context,
    private val diagnostics: SpeechDiagnostics) : SpeechEngine {
    private val lock = Any()
    private var handle = 0L
    private var native: SpeechNativeApi? = null
    private var options: SpeechOptions? = null
    private var gpuFailed = false
    private val model = RecognitionModel.bundled
    private val models = BundledSpeechModel(File(context.noBackupFilesDir, "speech-models"),
        SpeechAsset(model.file, model.size, model.sha256))

    override fun open(cancellation: TranscriptionCancellation): SpeechRuntime {
        val requested = SpeechOptions.read(context)
        cancellation.check()
        synchronized(lock) {
            if (handle != 0L && options == requested) {
                native!!.reset(handle)
                cancellation.check()
                return SpeechRuntime(native!!.backend(handle), requested.threads, true)
            }
        }
        releaseHandle()
        val path = models.install({ context.assets.open("models/${model.file}") }, cancellation::check).absolutePath
        cancellation.check()
        var api: SpeechNativeApi = CpuSpeechNative
        var opened = 0L
        if (requested.backend == "vulkan" && !gpuFailed && Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a") {
            try {
                api = VulkanSpeechNative
                opened = api.open(path, requested.threads)
            } catch (error: Exception) { gpuFailed = true; diagnostics.event("Vulkan unavailable; falling back to CPU", error)
            } catch (error: LinkageError) { gpuFailed = true; diagnostics.event("Vulkan library unavailable; falling back to CPU", error) }
        }
        if (opened == 0L) { api = CpuSpeechNative; opened = api.open(path, requested.threads) }
        if (opened == 0L) throw IOException("Cannot load ${model.displayName}")
        synchronized(lock) { native = api; handle = opened; options = requested }
        cancellation.check()
        return SpeechRuntime(api.backend(opened), requested.threads, false)
    }

    override fun transcribe(samples: FloatArray, cancellation: TranscriptionCancellation, final: Boolean,
        segment: (Int, String) -> Unit): Int {
        cancellation.check()
        checkNotNull(options) { "Speech model is not open" }
        val chunk = prepareSpeechChunk(model, samples, final)
        val pcm = chunk.pcm
        val complete = chunk.complete
        val (api, current) = synchronized(lock) { requireNotNull(native) to handle }
        var committed = 0
        var committedText = ""
        val callback = NativeSegment { completed, bytes ->
            cancellation.check()
            val text = bytes.toString(Charsets.UTF_8)
            segment(completed, text)
            committed = completed
            committedText = text
        }
        val result = try { api.transcribe(current, pcm, complete, callback) } catch (error: IOException) {
            if (api === CpuSpeechNative) { releaseHandle(); throw error }
            cancellation.check()
            diagnostics.event("Vulkan run failed; resuming committed PCM boundary on CPU", error)
            gpuFailed = true
            releaseHandle()
            open(cancellation)
            val base = committed
            val prefix = committedText
            if (base == pcm.size) return base
            val fallback = synchronized(lock) { requireNotNull(native) to handle }
            val consumed = try { fallback.first.transcribe(fallback.second, pcm.copyOfRange(base, pcm.size), complete,
                NativeSegment { count, bytes ->
                    cancellation.check()
                    segment(base + count, listOf(prefix, bytes.toString(Charsets.UTF_8)).filter { it.isNotBlank() }.joinToString(" "))
                }) } catch (failure: IOException) { releaseHandle(); throw failure }
            if (consumed < 0) throw IOException("Speech CPU recovery failed")
            base + consumed
        }
        cancellation.check()
        if (result < 0) throw IOException("Speech inference failed")
        return result
    }

    override fun cancel() = synchronized(lock) { if (handle != 0L) native?.abort(handle); Unit }
    private fun releaseHandle() = synchronized(lock) {
        if (handle != 0L) native?.close(handle)
        handle = 0; native = null; options = null
    }
    override fun close() { releaseHandle(); gpuFailed = false }
}
