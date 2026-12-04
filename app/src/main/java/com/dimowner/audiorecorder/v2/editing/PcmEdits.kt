package com.dimowner.audiorecorder.v2.editing

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/** Streaming PCM operations: memory use is independent of the recording length. */
object PcmEdits {
    data class Result(val audio: EditedAudio, val clippedSamples: Long, val amplitudes: IntArray, val peakAbsolute: Double = 0.0)

    fun pcm16(source: File, target: File, info: WaveInfo, check: () -> Unit): File {
        val format = ByteBuffer.wrap(info.format).order(ByteOrder.LITTLE_ENDIAN)
        var type = format.getShort(0).toInt() and 65535
        if (type == 65534) { require(info.format.size >= 40); type = format.getShort(24).toInt() and 65535 }
        val bits = format.getShort(14).toInt() and 65535
        require(type == 1 && bits in listOf(8, 16, 24, 32) || type == 3 && bits in listOf(32, 64))
        require(info.frameBytes == info.channels * (bits / 8))
        if (format.getShort(0).toInt() == 1 && bits == 16) return source
        RandomAccessFile(source, "r").use { input -> RandomAccessFile(target, "rw").use { output ->
            output.setLength(0)
            val count = info.dataBytes / (bits / 8)
            WaveFile.header(output, WaveFile.pcmFormat(info.rate, info.channels), count * 2)
            input.seek(info.dataOffset)
            val buffer = ByteArray((64 * 1024 / info.frameBytes).coerceAtLeast(1) * info.frameBytes)
            var left = info.dataBytes
            while (left > 0) {
                check()
                val n = minOf(left, buffer.size.toLong()).toInt(); input.readFully(buffer, 0, n)
                val pcm = ByteBuffer.wrap(buffer, 0, n).order(ByteOrder.LITTLE_ENDIAN)
                val result = ByteBuffer.allocate(n / (bits / 8) * 2).order(ByteOrder.LITTLE_ENDIAN)
                while (pcm.hasRemaining()) {
                    val value = if (type == 3) {
                        val v = if (bits == 64) pcm.double else pcm.float.toDouble()
                        (if (v.isFinite()) v.coerceIn(-1.0, 1.0) * 32767 else 0.0).roundToInt()
                    } else when (bits) {
                        8 -> ((pcm.get().toInt() and 255) - 128) shl 8
                        16 -> pcm.short.toInt()
                        24 -> { pcm.get(); (pcm.get().toInt() and 255) or (pcm.get().toInt() shl 8) }
                        else -> pcm.int shr 16
                    }
                    result.putShort(value.toShort())
                }
                output.write(result.array()); left -= n
            }
            output.fd.sync()
        } }
        return target
    }

    /** A dry run counts clipping using the same samples and rounding as the saved output. */
    fun render(source: File, target: File?, segments: List<AudioSegment>, check: () -> Unit): Result {
        val info = requireNotNull(WaveFile.inspect(source))
        require(ByteBuffer.wrap(info.format).order(ByteOrder.LITTLE_ENDIAN).getShort(0).toInt() == 1 && info.frameBytes == info.channels * 2)
        segments.validateSegments(maxOf(info.duration, segments.maxOf { segment -> maxOf(segment.end,
            segment.layers.orEmpty().maxOfOrNull { (it.sourceStartUs + segment.durationUs + 999) / 1000 } ?: 0) }))
        val frames = info.dataBytes / info.frameBytes
        fun first(segment: AudioSegment) = (segment.firstUs * info.rate / 1_000_000).coerceIn(0, frames)
        fun last(segment: AudioSegment) = if (segment.lastUs >= info.duration * 1000) frames else
            (segment.lastUs * info.rate / 1_000_000).coerceIn(0, frames)
        val dataBytes = segments.sumOf { (last(it) - first(it)) * info.frameBytes }
        require(dataBytes > 0)
        var clipped = 0L
        var peakAbsolute = 0.0
        val totalFrames = dataBytes / info.frameBytes
        val peaks = IntArray((totalFrames * 100 / info.rate).coerceIn(1, 262144).toInt())
        var sampleIndex = 0L
        val output = target?.let { RandomAccessFile(it, "rw") }
        try {
            output?.setLength(0); if (output != null) WaveFile.header(output, WaveFile.pcmFormat(info.rate, info.channels), dataBytes)
            RandomAccessFile(source, "r").use { input ->
                val chunkFrames = (64 * 1024 / info.frameBytes).coerceAtLeast(1)
                for (segment in segments) {
                    val voices = segment.voices()
                    val gains = voices.map { Math.pow(10.0, it.gainDb / 20.0) }
                    val voiceBuffers = voices.map { ByteArray(chunkFrames * info.frameBytes) }
                    val total = last(segment) - first(segment)
                    var processed = 0L
                    while (processed < total) {
                        check()
                        val count = minOf(chunkFrames.toLong(), total - processed).toInt()
                        val n = count * info.frameBytes
                        val buffers = voices.mapIndexed { index, voice ->
                            val buffer = voiceBuffers[index]
                            val sourceFrame = voice.sourceStartUs * info.rate / 1_000_000 + processed
                            val available = minOf(count.toLong(), (frames - sourceFrame).coerceAtLeast(0)).toInt() * info.frameBytes
                            input.seek(info.dataOffset + sourceFrame * info.frameBytes)
                            input.readFully(buffer, 0, available)
                            if (available < n) buffer.fill(0, available, n)
                            ByteBuffer.wrap(buffer, 0, n).order(ByteOrder.LITTLE_ENDIAN)
                        }
                        val outputBuffer = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
                        val levels = DoubleArray(voices.size)
                        for (frame in 0 until count) {
                            val time = (processed + frame) * 1000.0 / info.rate
                            for (index in voices.indices) levels[index] = voices[index].envelopes.orEmpty()
                                .fold(gains[index]) { gain, curve -> gain * curve.at(time) }
                            repeat(info.channels) {
                                var value = 0.0
                                for (index in voices.indices) value += buffers[index].short * levels[index]
                                peakAbsolute = maxOf(peakAbsolute, abs(value))
                                val sample = value.roundToInt()
                                if (sample < -32768 || sample > 32767) clipped++
                                val limited = sample.coerceIn(-32768, 32767)
                                val bin = (sampleIndex++ / info.channels * peaks.size / totalFrames).toInt().coerceIn(peaks.indices)
                                peaks[bin] = maxOf(peaks[bin], abs(limited))
                                outputBuffer.putShort(limited.toShort())
                            }
                        }
                        output?.write(outputBuffer.array()); processed += count
                    }
                }
            }
            output?.fd?.sync()
        } finally { output?.close() }
        return Result(EditedAudio(target ?: source, (dataBytes / info.frameBytes * 1000 / info.rate).coerceAtLeast(1),
            info.rate, info.channels, info.rate * info.channels * 16), clipped, IntArray(peaks.size) { kotlin.math.sqrt(peaks[it].toDouble()).toInt() }, peakAbsolute)
    }
}
