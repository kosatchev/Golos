package com.dimowner.audiorecorder.v2.transcription

import androidx.annotation.Keep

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
