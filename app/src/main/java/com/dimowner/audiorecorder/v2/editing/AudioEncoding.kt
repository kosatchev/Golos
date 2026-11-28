package com.dimowner.audiorecorder.v2.editing

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.core.net.toUri
import com.dimowner.audiorecorder.v2.library.LibraryPaths
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** AUTO copies compatible packets; sample processing otherwise produces PCM WAVE. */
enum class AudioEditOutput { AUTO, WAV, ORIGINAL }

data class AudioExportProfile(val mime: String, val rate: Int, val channels: Int, val bitrate: Int,
    val extension: String, val packetSilence: Boolean) {
    fun encoderFormat() = MediaFormat.createAudioFormat(mime, rate, channels).apply {
        if (mime == MediaFormat.MIMETYPE_AUDIO_FLAC) setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5)
        else setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
    }
    fun encoderAvailable(): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(encoderFormat()) != null
}

object AudioEncoding {
    private val aacRates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    fun inspect(context: Context, path: String, extension: String = path.substringAfterLast('.').lowercase()): AudioExportProfile? {
        val resolved = LibraryPaths.resolve(context, path)
        val extractor = MediaExtractor()
        try {
            if (resolved.startsWith("content://")) extractor.setDataSource(context, resolved.toUri(), null) else extractor.setDataSource(resolved)
            val format = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            return profile(format, extension)?.takeIf { it.encoderAvailable() }
        } finally { extractor.release() }
    }
    fun profile(format: MediaFormat, extension: String): AudioExportProfile? {
        val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val bitrate = if (format.containsKey(MediaFormat.KEY_BIT_RATE)) format.getInteger(MediaFormat.KEY_BIT_RATE) else 0
        return when (mime) {
            MediaFormat.MIMETYPE_AUDIO_AAC -> AudioExportProfile(mime, rate, channels,
                bitrate.takeIf { it > 0 } ?: 128_000, if (extension in listOf("aac", "mp4", "3gp")) extension else "m4a", aacConfig(format) != null)
            MediaFormat.MIMETYPE_AUDIO_AMR_NB, MediaFormat.MIMETYPE_AUDIO_AMR_WB -> {
                if (channels != 1 || rate != if (mime == MediaFormat.MIMETYPE_AUDIO_AMR_NB) 8000 else 16000) return null
                val rates = if (rate == 8000) intArrayOf(4750, 5150, 5900, 6700, 7400, 7950, 10200, 12200)
                    else intArrayOf(6600, 8850, 12650, 14250, 15850, 18250, 19850, 23050, 23850)
                AudioExportProfile(mime, rate, channels, rates.minBy { kotlin.math.abs(it - (bitrate.takeIf { it > 0 } ?: rates.last())) },
                    if (extension in listOf("amr", "awb", "3gpp")) extension else "3gp", true)
            }
            MediaFormat.MIMETYPE_AUDIO_FLAC -> AudioExportProfile(mime, rate, channels, rate * channels * 16, "flac", false)
            MediaFormat.MIMETYPE_AUDIO_OPUS -> if (android.os.Build.VERSION.SDK_INT >= 29)
                AudioExportProfile(mime, rate, channels, bitrate.takeIf { it > 0 } ?: 128_000,
                    if (extension == "opus") "opus" else "ogg", false) else null
            else -> null // No Android MP3 encoder; an unavailable format is never silently substituted.
        }
    }
    /** Only ordinary 1024-sample AAC-LC with a channel configuration is safe to splice. */
    fun aacConfig(format: MediaFormat): ByteArray? {
        val csd = format.getByteBuffer("csd-0")?.duplicate() ?: return null
        if (csd.remaining() !in listOf(2, 5)) return null
        val config = ByteArray(csd.remaining()).also(csd::get)
        // FFmpeg also writes the standard SBR extension with sbrPresentFlag=0 for LC.
        if (config.size == 5 && !config.copyOfRange(2, 5).contentEquals(byteArrayOf(0x56, 0xe5.toByte(), 0))) return null
        val bytes = config.copyOf(2)
        val bits = ((bytes[0].toInt() and 255) shl 8) or (bytes[1].toInt() and 255)
        val rateIndex = (bits shr 7) and 15
        val channels = (bits shr 3) and 15
        return bytes.takeIf { bits shr 11 == 2 && bits and 7 == 0 && rateIndex in aacRates.indices &&
            aacRates[rateIndex] == format.getInteger(MediaFormat.KEY_SAMPLE_RATE) && channels in 1..2 &&
            channels == format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
    }

    /** Encodes PCM incrementally, retaining timestamps reported by the encoder. */
    fun encode(source: File, target: File, profile: AudioExportProfile, check: () -> Unit, align: Boolean = true): EditedAudio {
        val wave = requireNotNull(WaveFile.inspect(source))
        require(wave.rate == profile.rate && wave.channels == profile.channels && wave.frameBytes == wave.channels * 2)
        val delay = if (align && profile.mime in listOf(MediaFormat.MIMETYPE_AUDIO_AAC, MediaFormat.MIMETYPE_AUDIO_AMR_NB, MediaFormat.MIMETYPE_AUDIO_AMR_WB)) encoderDelay(target.parentFile!!, profile, check) else 0L
        val encoderName = requireNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(profile.encoderFormat())) { "Original audio encoder unavailable" }
        val codec = MediaCodec.createByCodecName(encoderName)
        var started = false
        var sink: EncodedSink? = null
        try {
            codec.configure(profile.encoderFormat(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start(); started = true
            RandomAccessFile(source, "r").use { input ->
                input.seek(wave.dataOffset)
                var read = 0L; var sentEnd = false; var finished = false
                var idle = 0
                val info = MediaCodec.BufferInfo()
                while (!finished) {
                    check()
                    var progress = false
                    if (!sentEnd) {
                        val index = codec.dequeueInputBuffer(10_000)
                        if (index >= 0) {
                            val buffer = requireNotNull(codec.getInputBuffer(index)).apply { clear() }
                            val count = minOf(wave.dataBytes - read, (buffer.remaining() / wave.frameBytes * wave.frameBytes).toLong()).toInt()
                            require(count > 0 || read == wave.dataBytes)
                            if (count > 0) buffer.put(ByteArray(count).also(input::readFully))
                            val pts = read / wave.frameBytes * 1_000_000 / wave.rate
                            sentEnd = count == 0
                            codec.queueInputBuffer(index, 0, count, pts, if (sentEnd) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                            read += count; progress = true
                        }
                    }
                    val index = codec.dequeueOutputBuffer(info, 10_000)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        check(sink == null)
                        sink = EncodedSink(target, profile, codec.outputFormat, wave.duration)
                        progress = true
                    } else if (index >= 0) {
                        try {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0)
                                requireNotNull(sink).write(requireNotNull(codec.getOutputBuffer(index)), info)
                            finished = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        } finally { codec.releaseOutputBuffer(index, false) }
                        progress = true
                    }
                    idle = if (progress) 0 else idle + 1
                    if (idle > 1500) throw IOException("Audio encoder stalled")
                }
            }
            requireNotNull(sink).finish()
        } finally {
            sink?.close()
            if (started) try { codec.stop() } catch (_: Exception) { }
            codec.release()
        }
        val raw = profile.extension in listOf("aac", "amr", "awb")
        val frames = wave.dataBytes / wave.frameBytes
        val containerTrims = profile.extension in listOf("m4a", "mp4", "3gp", "3gpp")
        if (align && containerTrims) Mp4AudioTiming.trim(target, delay, frames, wave.rate)
        if (profile.extension == "flac") RandomAccessFile(target, "rw").use { file ->
            file.seek(18); val field = file.readLong()
            require(frames < 1L shl 36)
            file.seek(18); file.writeLong((field and (-1L shl 36)) or frames)
            file.fd.sync()
        }
        val physicalDuration = requireNotNull(sink).encodedFrames * 1000 / wave.rate
        return EditedAudio(target, duration(target, if (align && !raw || profile.mime == MediaFormat.MIMETYPE_AUDIO_FLAC) wave.duration else physicalDuration), wave.rate, wave.channels, profile.bitrate,
            timelineOffsetMs = if (align && raw) (delay * 1000.0 / wave.rate).toLong() else 0)
    }

    /** Match the duration used by library indexing, including container-specific padding metadata. */
    fun duration(file: File, fallback: Long): Long {
        val input = MediaExtractor()
        try {
            input.setDataSource(file.path)
            val format = (0 until input.trackCount).map(input::getTrackFormat)
                .first { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            if (format.containsKey(MediaFormat.KEY_DURATION)) {
                val value = format.getLong(MediaFormat.KEY_DURATION) / 1000
                if (value > 0) return value
            }
            return fallback.coerceAtLeast(1)
        } finally { input.release() }
    }

    /** Measure the selected device encoder's priming instead of assuming an AAC/AMR delay. */
    private fun encoderDelay(directory: File, profile: AudioExportProfile, check: () -> Unit): Long {
        val work = File(directory, "encoder-timing").apply { kotlin.check(mkdir()) }
        try {
            val marker = profile.rate / 3
            val speechProbe = if (profile.mime == MediaFormat.MIMETYPE_AUDIO_AAC) null else EncoderPriming.probe(profile.rate)
            val pcm = File(work, "pulse.wav")
            RandomAccessFile(pcm, "rw").use { out ->
                WaveFile.header(out, WaveFile.pcmFormat(profile.rate, profile.channels), profile.rate * profile.channels * 2L)
                val bytes = java.nio.ByteBuffer.allocate(profile.rate * profile.channels * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until profile.rate) repeat(profile.channels) {
                    bytes.putShort(speechProbe?.get(i) ?: if (i == marker) 30000.toShort() else 0.toShort())
                }
                out.write(bytes.array())
            }
            val export = profile.copy(extension = if (profile.mime == MediaFormat.MIMETYPE_AUDIO_AAC) "m4a" else "3gp")
            val encoded = File(work, "pulse.${export.extension}")
            encode(pcm, encoded, export, check, align = false)
            val decoded = AudioFileEditor().pcm(encoded, work, 2000, check)
            val info = requireNotNull(WaveFile.inspect(decoded))
            if (speechProbe != null) {
                val samples = ShortArray((info.dataBytes / info.frameBytes).toInt())
                RandomAccessFile(decoded, "r").use { input ->
                    input.seek(info.dataOffset)
                    for (frame in samples.indices) {
                        if (frame % 4096 == 0) check()
                        samples[frame] = java.lang.Short.reverseBytes(input.readShort())
                        repeat(info.channels - 1) { input.readShort() }
                    }
                }
                return EncoderPriming.delay(speechProbe, samples, profile.rate, check)
            }
            var peak = 0; var peakFrame = 0L
            RandomAccessFile(decoded, "r").use { input ->
                input.seek(info.dataOffset)
                for (frame in 0 until info.dataBytes / info.frameBytes) {
                    if (frame % 4096 == 0L) check()
                    repeat(info.channels) {
                        val value = kotlin.math.abs(java.lang.Short.reverseBytes(input.readShort()).toInt())
                        if (value > peak) { peak = value; peakFrame = frame }
                    }
                }
            }
            require(peak > 500 && peakFrame - marker in 0..profile.rate / 4L) { "Cannot determine encoder priming" }
            return peakFrame - marker
        } finally { work.deleteRecursively() }
    }

    /** Generate silence with the device's encoder and require exactly the source decoder configuration. */
    fun silence(directory: File, sourceFormat: MediaFormat, profile: AudioExportProfile, check: () -> Unit): ByteArray {
        require(profile.packetSilence)
        val pcm = File(directory, "silence.wav")
        val encoded = File(directory, "silence.${if (profile.mime == MediaFormat.MIMETYPE_AUDIO_AAC) "m4a" else "3gp"}")
        try {
            RandomAccessFile(pcm, "rw").use { out ->
                WaveFile.header(out, WaveFile.pcmFormat(profile.rate, profile.channels), profile.rate * profile.channels * 2L)
                out.write(ByteArray(profile.rate * profile.channels * 2))
            }
            encode(pcm, encoded, profile.copy(extension = encoded.extension), check, align = false)
            val input = MediaExtractor()
            try {
                input.setDataSource(encoded.path)
                val format = input.getTrackFormat(0)
                require(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == profile.rate && format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == profile.channels)
                if (profile.mime == MediaFormat.MIMETYPE_AUDIO_AAC)
                    require(requireNotNull(aacConfig(sourceFormat)).contentEquals(aacConfig(format))) { "Incompatible AAC silence configuration" }
                input.selectTrack(0)
                input.seekTo(500_000, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val buffer = ByteBuffer.allocate(64 * 1024)
                val size = input.readSampleData(buffer, 0)
                require(size > 0)
                val frame = if (profile.mime == MediaFormat.MIMETYPE_AUDIO_AAC) AmrFrames.Frame(0, size)
                    else AmrFrames.parse(buffer, size, profile.mime == MediaFormat.MIMETYPE_AUDIO_AMR_WB).first()
                return ByteArray(frame.size).also { buffer.position(frame.offset); buffer.get(it) }
            } finally { input.release() }
        } finally { pcm.delete(); encoded.delete() }
    }

    internal class EncodedSink(target: File, private val profile: AudioExportProfile, format: MediaFormat, private val duration: Long) {
        private val raw = profile.extension in listOf("aac", "amr", "awb", "flac")
        private val file = if (raw) target.outputStream() else null
        private val muxer = if (raw) null else MediaMuxer(target.path,
            when {
                profile.extension in listOf("3gp", "3gpp") -> MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP
                profile.extension in listOf("opus", "ogg") && android.os.Build.VERSION.SDK_INT >= 29 -> MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
                else -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            })
        private val track = muxer?.addTrack(format) ?: -1
        private var ended = false
        private var firstUs: Long? = null
        private var lastUs = -1L
        var encodedFrames = 0L
            private set
        init {
            muxer?.start()
            if (profile.extension == "flac") {
                val config = requireNotNull(format.getByteBuffer("csd-0")).duplicate()
                val header = ByteArray(config.remaining()).also(config::get)
                require(header.size >= 42 && header.take(4).toByteArray().toString(Charsets.US_ASCII) == "fLaC")
                if (header.size == 42) header[4] = (header[4].toInt() or 0x80).toByte()
                file!!.write(header)
            }
            if (profile.extension in listOf("amr", "awb")) file!!.write((if (profile.rate == 8000) "#!AMR\n" else "#!AMR-WB\n").toByteArray(Charsets.US_ASCII))
        }
        fun write(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            encodedFrames += if (profile.mime == MediaFormat.MIMETYPE_AUDIO_AAC) 1024 else profile.rate / 50
            val bytes = buffer.duplicate().apply { position(info.offset); limit(info.offset + info.size) }
            if (file != null) {
                if (profile.extension == "aac") {
                    val index = aacRates.indexOf(profile.rate); require(index >= 0)
                    val size = info.size + 7; require(size < 8192)
                    file.write(byteArrayOf(0xff.toByte(), 0xf1.toByte(), ((1 shl 6) or (index shl 2) or (profile.channels shr 2)).toByte(),
                        (((profile.channels and 3) shl 6) or (size shr 11)).toByte(), (size shr 3).toByte(),
                        (((size and 7) shl 5) or 0x1f).toByte(), 0xfc.toByte()))
                }
                file.write(ByteArray(info.size).also(bytes::get))
            } else {
                val first = firstUs ?: info.presentationTimeUs.also { firstUs = it }
                // Keep priming packets for the decoder; the edit list trims their audible duration.
                val adjusted = MediaCodec.BufferInfo().apply { set(info.offset, info.size, info.presentationTimeUs - first, info.flags) }
                lastUs = adjusted.presentationTimeUs
                muxer!!.writeSampleData(track, buffer, adjusted)
            }
        }
        fun finish(actualDuration: Long = duration) {
            if (muxer != null) {
                val end = MediaCodec.BufferInfo().apply { set(0, 0, actualDuration * 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM) }
                if (profile.extension !in listOf("opus", "ogg") && end.presentationTimeUs > lastUs) muxer.writeSampleData(track, ByteBuffer.allocate(0), end)
                muxer.stop()
            }
            file?.flush(); file?.fd?.sync(); ended = true
        }
        fun close() {
            if (muxer != null) {
                if (!ended) {
                    try { muxer.stop() } catch (_: Exception) { }
                    // Some Android muxers try stop() again inside release(). Preserve the original failure.
                    try { muxer.release() } catch (error: RuntimeException) { timber.log.Timber.w(error, "Could not release failed muxer") }
                } else muxer.release()
            }
            file?.close()
        }
    }
}
