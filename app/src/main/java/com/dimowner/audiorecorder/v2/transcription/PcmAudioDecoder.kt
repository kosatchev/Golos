package com.dimowner.audiorecorder.v2.transcription

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import javax.inject.Inject

/** Stateful linear resampling: chunk boundaries do not drop or duplicate PCM samples. */
class MonoResampler(private val sourceRate: Int, private val emit: (Float) -> Unit) {
    init { require(sourceRate > 0) }
    private var index = 0L
    private var next = 0.0
    private var previous = 0f
    fun accept(sample: Float) {
        while (next <= index) {
            val fraction = (next - (index - 1)).coerceIn(0.0, 1.0).toFloat()
            emit(if (index == 0L) sample else previous + (sample - previous) * fraction)
            next += sourceRate / 16000.0
        }
        previous = sample
        index++
    }
}

class PcmAudioDecoder @Inject constructor() {
    fun decode(file: File, check: () -> Unit, consume: (FloatArray, Long) -> Unit) =
        decodeSlice(file, 0, null, check, consume)

    fun decodeRange(file: File, startMs: Long, endMs: Long, check: () -> Unit, consume: (FloatArray, Long) -> Unit) {
        require(startMs >= 0 && endMs > startMs)
        decodeSlice(file, startMs, endMs, check, consume)
    }

    private fun decodeSlice(file: File, startMs: Long, endMs: Long?, check: () -> Unit, consume: (FloatArray, Long) -> Unit) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            if (startMs > 0) extractor.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            var buffer = FloatArray(60 * 16000)
            var count = 0
            var offset = 0L
            val emit: (Float) -> Unit = { sample ->
                buffer[count++] = sample.coerceIn(-1f, 1f)
                if (count == buffer.size) { check(); consume(buffer, offset); offset += count; buffer = FloatArray(buffer.size); count = 0 }
            }
            var resampler = MonoResampler(rate, emit)
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            while (!outputDone) {
                check()
                if (!inputDone) {
                    val input = decoder.dequeueInputBuffer(10000)
                    if (input >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(input)!!, 0)
                        if (size < 0 || endMs != null && extractor.sampleTime >= endMs * 1000) {
                            decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val output = decoder.dequeueOutputBuffer(info, 10000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val decoded = decoder.outputFormat
                    val newRate = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (newRate != rate) { rate = newRate; resampler = MonoResampler(rate, emit) }
                    channels = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    require(channels > 0)
                    encoding = if (decoded.containsKey(MediaFormat.KEY_PCM_ENCODING)) decoded.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                } else if (output >= 0) {
                    try {
                        if (info.size == 0) {
                            outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            continue
                        }
                        val pcm = decoder.getOutputBuffer(output)!!.order(ByteOrder.LITTLE_ENDIAN)
                        pcm.position(info.offset); pcm.limit(info.offset + info.size)
                        val width = when (encoding) {
                            AudioFormat.ENCODING_PCM_16BIT -> 2
                            AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
                            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                            AudioFormat.ENCODING_PCM_8BIT -> 1
                            else -> throw IOException("Unsupported PCM encoding")
                        }
                        var frame = 0L
                        while (pcm.remaining() >= width * channels) {
                            val timeUs = info.presentationTimeUs + frame++ * 1_000_000 / rate
                            var mono = 0f
                            repeat(channels) {
                                mono += when (encoding) {
                                    AudioFormat.ENCODING_PCM_FLOAT -> pcm.float
                                    AudioFormat.ENCODING_PCM_32BIT -> pcm.int / 2147483648f
                                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                                        val value = (pcm.get().toInt() and 255) or ((pcm.get().toInt() and 255) shl 8) or (pcm.get().toInt() shl 16)
                                        value / 8388608f
                                    }
                                    AudioFormat.ENCODING_PCM_8BIT -> ((pcm.get().toInt() and 255) - 128) / 128f
                                    else -> pcm.short / 32768f
                                }
                            }
                            if (endMs == null || timeUs >= startMs * 1000 && timeUs < endMs * 1000)
                                resampler.accept(mono / channels)
                        }
                        outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    } finally { decoder.releaseOutputBuffer(output, false) }
                }
            }
            if (count > 0) consume(buffer.copyOf(count), offset)
        } finally {
            try { codec?.stop() } finally { codec?.release(); extractor.release() }
        }
    }
}
