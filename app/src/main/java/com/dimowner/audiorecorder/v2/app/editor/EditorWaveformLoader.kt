package com.dimowner.audiorecorder.v2.app.editor

import androidx.core.net.toUri
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.dimowner.audiorecorder.v2.library.LibraryPaths
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

data class EditorWaveformData(val start: Long, val end: Long, val amplitudes: IntArray)

/** One full-file decode per editor session, only for recordings with no persisted amplitudes. */
internal class EditorWaveformLoader {
    fun load(context: Context, path: String, start: Long, end: Long, bins: Int, check: () -> Unit): EditorWaveformData {
        require(start >= 0 && end > start && bins > 0)
        val extractor = MediaExtractor()
        try {
            val source = LibraryPaths.resolve(context, path)
            if (source.startsWith("content://") || source.startsWith("file://")) {
                extractor.setDataSource(context, source.toUri(), null)
            } else extractor.setDataSource(source)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            extractor.seekTo(start * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            if (format.getString(MediaFormat.KEY_MIME) == "audio/raw") {
                return readRaw(extractor, format, start, end, bins, check)
            }
            return decode(extractor, format, start, end, bins, check)
        } finally { extractor.release() }
    }

    private fun readRaw(input: MediaExtractor, format: MediaFormat, start: Long, end: Long, bins: Int,
        check: () -> Unit): EditorWaveformData {
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            else AudioFormat.ENCODING_PCM_16BIT
        val peaks = IntArray(bins)
        val maximum = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 256 * 1024
        require(maximum in 0..8 * 1024 * 1024)
        val buffer = ByteBuffer.allocateDirect(maxOf(maximum, 64 * 1024)).order(ByteOrder.LITTLE_ENDIAN)
        while (input.sampleTime >= 0 && input.sampleTime < end * 1000) {
            check()
            buffer.clear()
            val count = input.readSampleData(buffer, 0)
            if (count < 0) break
            buffer.position(0); buffer.limit(count)
            collectPeaks(buffer, encoding, channels, rate, input.sampleTime, start, end, peaks, check)
            input.advance()
        }
        return waveformData(start, end, peaks)
    }

    private fun decode(input: MediaExtractor, format: MediaFormat, start: Long, end: Long, bins: Int,
        check: () -> Unit): EditorWaveformData {
        val decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
        var running = false
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        val peaks = IntArray(bins)
        try {
            decoder.configure(format, null, null, 0)
            decoder.start(); running = true
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleIterations = 0
            while (!outputDone) {
                check()
                var madeProgress = false
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val time = input.sampleTime
                        val bytes = if (time >= 0 && time < end * 1000)
                            input.readSampleData(requireNotNull(decoder.getInputBuffer(index)), 0) else -1
                        if (bytes < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, bytes, time, 0)
                            input.advance()
                        }
                        madeProgress = true
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val decoded = decoder.outputFormat
                    rate = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    encoding = if (decoded.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        decoded.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    madeProgress = true
                } else if (index >= 0) {
                    try {
                        if (info.size > 0) {
                            val pcm = requireNotNull(decoder.getOutputBuffer(index)).order(ByteOrder.LITTLE_ENDIAN)
                            pcm.limit(info.offset + info.size); pcm.position(info.offset)
                            collectPeaks(pcm, encoding, channels, rate, info.presentationTimeUs, start, end, peaks, check)
                        }
                        outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || info.presentationTimeUs >= end * 1000
                    } finally { decoder.releaseOutputBuffer(index, false) }
                    madeProgress = true
                }
                idleIterations = if (madeProgress) 0 else idleIterations + 1
                require(idleIterations < 500) { "Waveform decoder stalled" }
            }
        } finally {
            try { if (running) decoder.stop() } finally { decoder.release() }
        }
        return waveformData(start, end, peaks)
    }

    private fun waveformData(start: Long, end: Long, peaks: IntArray) = EditorWaveformData(start, end,
        IntArray(peaks.size) { (sqrt(peaks[it] / 32768.0) * 32767).toInt() })
}

internal fun collectPeaks(pcm: ByteBuffer, encoding: Int, channels: Int, rate: Int, timestampUs: Long,
    start: Long, end: Long, peaks: IntArray, check: () -> Unit) {
    require(channels > 0 && rate > 0 && end > start && peaks.isNotEmpty())
    val width = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 1
        AudioFormat.ENCODING_PCM_16BIT -> 2
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
        else -> error("Unsupported PCM encoding")
    }
    var frame = 0L
    while (pcm.remaining() >= width * channels) {
        if (frame % 1024 == 0L) check()
        val timeUs = timestampUs + frame++ * 1_000_000 / rate
        var peak = 0
        repeat(channels) {
            val sample = when (encoding) {
                AudioFormat.ENCODING_PCM_8BIT -> ((pcm.get().toInt() and 255) - 128) shl 8
                AudioFormat.ENCODING_PCM_FLOAT -> (pcm.float.coerceIn(-1f, 1f) * 32767).toInt()
                AudioFormat.ENCODING_PCM_32BIT -> pcm.int shr 16
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> { pcm.get(); (pcm.get().toInt() and 255) or (pcm.get().toInt() shl 8) }
                else -> pcm.short.toInt()
            }
            peak = maxOf(peak, abs(sample))
        }
        if (timeUs >= start * 1000 && timeUs < end * 1000) {
            val bin = ((timeUs - start * 1000) * peaks.size / ((end - start) * 1000)).toInt().coerceIn(peaks.indices)
            peaks[bin] = maxOf(peaks[bin], peak)
        }
    }
}
