package com.dimowner.audiorecorder.v2.editing

import android.media.*
import android.os.Build
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class EditedAudio(val file: File, val duration: Long, val rate: Int, val channels: Int, val bitrate: Int, val sourceStartUs: Long = 0, val timelineOffsetMs: Long = 0)

/** Encoded AAC/AMR packets are retained; other codecs decode to PCM WAVE at the source rate. */
class AudioFileEditor {
    fun pcm(source: File, directory: File, duration: Long, check: () -> Unit): File {
        WaveFile.inspect(source)?.let { return PcmEdits.pcm16(source, File(directory, "pcm.wav"), it, check) }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source.path)
            val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it)
                .getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            extractor.selectTrack(track)
            return decode(extractor, extractor.getTrackFormat(track), directory, 0, duration + 1000, check).file
        } finally { extractor.release() }
    }

    fun cut(source: File, directory: File, start: Long, end: Long, check: () -> Unit): EditedAudio {
        require(start >= 0 && end > start)
        WaveFile.inspect(source)?.let { wave ->
            val file = File(directory, "clip.wav")
            WaveFile.cut(source, file, wave, start, end, check)
            val result = requireNotNull(WaveFile.inspect(file))
            return EditedAudio(file, result.duration, result.rate, result.channels, result.rate * result.frameBytes * 8, (start * result.rate / 1000) * 1_000_000 / result.rate)
        }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)
            return if (mime in listOf("audio/mp4a-latm", "audio/3gpp", "audio/amr-wb")) remux(extractor, format, directory, start, end, check)
            else decode(extractor, format, directory, start, end, check)
        } finally { extractor.release() }
    }

    private fun remux(input: MediaExtractor, format: MediaFormat, directory: File, start: Long, end: Long, check: () -> Unit): EditedAudio {
        val amr = format.getString(MediaFormat.KEY_MIME) != "audio/mp4a-latm"
        val file = File(directory, if (amr) "clip.3gp" else "clip.m4a")
        val muxer = MediaMuxer(file.path, if (amr) MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        var first = -1L; var last = 0L; var step = 0L
        try {
            val outputTrack = muxer.addTrack(format); muxer.start(); started = true
            input.seekTo(start * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val maximum = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 256 * 1024
            var buffer = ByteBuffer.allocateDirect(maxOf(maximum, 64 * 1024))
            val info = MediaCodec.BufferInfo()
            while (input.sampleTime >= 0 && input.sampleTime < end * 1000) {
                check()
                val time = input.sampleTime
                if (time >= start * 1000) {
                    require(input.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0)
                    val size = if (Build.VERSION.SDK_INT >= 28) input.sampleSize else buffer.capacity().toLong()
                    require(size in 0..(8L * 1024 * 1024))
                    if (size > buffer.capacity()) buffer = ByteBuffer.allocateDirect(size.toInt())
                    buffer.clear()
                    val bytes = input.readSampleData(buffer, 0)
                    if (bytes < 0) break
                    if (first < 0) first = time else step = time - last
                    last = time
                    info.set(0, bytes, time - first, if (input.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(outputTrack, buffer, info)
                }
                input.advance()
            }
            require(first >= 0) { "Empty cut" }
            muxer.stop(); started = false
        } finally { if (started) try { muxer.stop() } catch (_: Exception) {}; muxer.release() }
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val frameUs = if (amr) 20_000 else 1024_000_000L / rate
        return EditedAudio(file, ((last - first + step.takeIf { it > 0 }.let { it ?: frameUs }) / 1000).coerceAtLeast(1),
            rate, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), if (format.containsKey(MediaFormat.KEY_BIT_RATE)) format.getInteger(MediaFormat.KEY_BIT_RATE) else 0, first)
    }

    private fun decode(input: MediaExtractor, format: MediaFormat, directory: File, start: Long, end: Long, check: () -> Unit): EditedAudio {
        val file = File(directory, "clip.wav")
        val decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
        var started = false
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        var dataBytes = 0L
        var firstKeptTime = -1L
        try {
            decoder.configure(format, null, null, 0); decoder.start(); started = true
            var inputDone = false; var outputDone = false
            val info = MediaCodec.BufferInfo()
            RandomAccessFile(file, "rw").use { output ->
                output.setLength(0); WaveFile.header(output, WaveFile.pcmFormat(rate, channels), 0)
                while (!outputDone) {
                    check()
                    if (!inputDone) {
                        val index = decoder.dequeueInputBuffer(10000)
                        if (index >= 0) {
                            val count = input.readSampleData(decoder.getInputBuffer(index)!!, 0)
                            if (count < 0 || input.sampleTime >= end * 1000) {
                                decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                            } else { decoder.queueInputBuffer(index, 0, count, input.sampleTime, 0); input.advance() }
                        }
                    }
                    val index = decoder.dequeueOutputBuffer(info, 10000)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val decoded = decoder.outputFormat
                        val newRate = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val newChannels = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        require(dataBytes == 0L || rate == newRate && channels == newChannels)
                        rate = newRate; channels = newChannels
                        encoding = if (decoded.containsKey(MediaFormat.KEY_PCM_ENCODING)) decoded.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    } else if (index >= 0) try {
                        if (info.size > 0) {
                            val pcm = decoder.getOutputBuffer(index)!!.order(ByteOrder.LITTLE_ENDIAN)
                            pcm.limit(info.offset + info.size); pcm.position(info.offset)
                            val width = when (encoding) {
                                AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
                                AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                                AudioFormat.ENCODING_PCM_8BIT -> 1
                                AudioFormat.ENCODING_PCM_16BIT -> 2
                                else -> throw IOException("Unsupported PCM encoding")
                            }
                            var frame = 0L
                            val bytes = ByteBuffer.allocate(info.size / width * 2).order(ByteOrder.LITTLE_ENDIAN)
                            while (pcm.remaining() >= width * channels) {
                                val time = info.presentationTimeUs + frame++ * 1_000_000 / rate
                                repeat(channels) {
                                    val sample = when (encoding) {
                                        AudioFormat.ENCODING_PCM_FLOAT -> (pcm.float.coerceIn(-1f, 1f) * 32767).toInt()
                                        AudioFormat.ENCODING_PCM_32BIT -> pcm.int shr 16
                                        AudioFormat.ENCODING_PCM_24BIT_PACKED -> { pcm.get(); (pcm.get().toInt() and 255) or (pcm.get().toInt() shl 8) }
                                        AudioFormat.ENCODING_PCM_8BIT -> ((pcm.get().toInt() and 255) - 128) shl 8
                                        else -> pcm.short.toInt()
                                    }
                                    if (time >= start * 1000 && time < end * 1000) {
                                        if (firstKeptTime < 0) firstKeptTime = time
                                        bytes.putShort(sample.toShort())
                                    }
                                }
                            }
                            output.write(bytes.array(), 0, bytes.position()); dataBytes += bytes.position()
                        }
                        outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    } finally { decoder.releaseOutputBuffer(index, false) }
                }
                require(dataBytes > 0)
                WaveFile.header(output, WaveFile.pcmFormat(rate, channels), dataBytes); output.fd.sync()
            }
        } finally { try { if (started) decoder.stop() } finally { decoder.release() } }
        return EditedAudio(file, dataBytes / (channels * 2) * 1000 / rate, rate, channels, rate * channels * 16, firstKeptTime.coerceAtLeast(0))
    }
}
