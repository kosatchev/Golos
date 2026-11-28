package com.dimowner.audiorecorder.v2.editing

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

/** A packet can only be kept or replaced as a whole. Muting expands to every intersecting packet. */
internal class PacketTimeline(private val segments: List<AudioSegment>) {
    val mapping = mutableListOf<AudioSegment>()
    val mutedRanges = mutableListOf<LongRange>()
    var durationUs = 0L
        private set
    private var index = 0
    private fun advance(startUs: Long) { while (index < segments.size && segments[index].lastUs <= startUs) index++ }
    fun includes(startUs: Long): Boolean {
        advance(startUs)
        return index < segments.size && startUs >= segments[index].firstUs
    }
    fun muted(startUs: Long, endUs: Long): Boolean {
        advance(startUs)
        var i = index
        while (i < segments.size && segments[i].firstUs < endUs) {
            if (segments[i].packetMute) return true
            i++
        }
        return false
    }
    fun append(startUs: Long, endUs: Long, muted: Boolean = false) {
        require(endUs > startUs)
        val last = mapping.lastOrNull()
        if (last?.lastUs == startUs) mapping[mapping.lastIndex] = last.copy(end = (endUs + 999) / 1000, sourceEndUs = endUs)
        else mapping += AudioSegment(startUs / 1000, (endUs + 999) / 1000, sourceStartUs = startUs, sourceEndUs = endUs)
        val until = durationUs + endUs - startUs
        if (muted) {
            val previous = mutedRanges.lastOrNull()
            if (previous != null && previous.last + 1 == durationUs) mutedRanges[mutedRanges.lastIndex] = previous.first until until
            else mutedRanges += durationUs until until
        }
        durationUs = until
    }
}

data class PacketEditResult(val audio: EditedAudio, val mapping: List<AudioSegment>, val mutedRanges: List<LongRange>) {
    fun amplitudes(source: IntArray, sourceDuration: Long): IntArray {
        if (source.isEmpty()) return source
        val count = (source.size.toLong() * audio.duration / sourceDuration).coerceIn(1, 262144).toInt()
        var segment = 0; var offset = 0L; var silence = 0
        return IntArray(count) { index ->
            val time = index.toLong() * mapping.timelineUs / count
            while (segment < mapping.lastIndex && time >= offset + mapping[segment].durationUs) offset += mapping[segment++].durationUs
            while (silence < mutedRanges.size && mutedRanges[silence].last < time) silence++
            if (silence < mutedRanges.size && time in mutedRanges[silence]) 0 else {
                val point = mapping[segment].firstUs + time - offset
                source[(point * source.size / (sourceDuration * 1000)).toInt().coerceIn(source.indices)]
            }
        }
    }
}
object PacketAudioEdits {
    fun render(source: File, directory: File, segments: List<AudioSegment>, sourceDuration: Long, check: () -> Unit): PacketEditResult {
        require(segments.canCopyPackets)
        val input = MediaExtractor()
        var sink: AudioEncoding.EncodedSink? = null
        try {
            input.setDataSource(source.path)
            val track = (0 until input.trackCount).first { input.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            input.selectTrack(track)
            val format = input.getTrackFormat(track)
            val profile = requireNotNull(AudioEncoding.profile(format, source.extension))
            require(!segments.hasPacketMute || profile.packetSilence)
            val silence = if (segments.hasPacketMute) AudioEncoding.silence(directory, format, profile, check) else null
            val amr = profile.mime != MediaFormat.MIMETYPE_AUDIO_AAC
            val frameUs = if (profile.mime == MediaFormat.MIMETYPE_AUDIO_AAC) 1024_000_000.0 / profile.rate else 20_000.0
            val plan = PacketTimeline(segments)
            val target = File(directory, "clip.${profile.extension}")
            val output = AudioEncoding.EncodedSink(target, profile, format, sourceDuration)
            sink = output
            var buffer = ByteBuffer.allocateDirect(256 * 1024)
            val info = MediaCodec.BufferInfo()
            fun append(time: Long, end: Long, offset: Int, size: Int) {
                val until = minOf(end, sourceDuration * 1000)
                if (until <= time || !plan.includes(time)) return
                val muted = plan.muted(time, until)
                val packet = if (muted) ByteBuffer.wrap(requireNotNull(silence)) else buffer
                info.set(if (muted) 0 else offset, if (muted) silence!!.size else size, plan.durationUs, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                output.write(packet, info)
                plan.append(time, until, muted)
            }
            input.seekTo(segments.first().firstUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            while (input.sampleTrackIndex >= 0 && input.sampleTime < segments.last().lastUs) {
                check()
                val time = input.sampleTime
                val needed = if (android.os.Build.VERSION.SDK_INT >= 28) input.sampleSize else buffer.capacity().toLong()
                require(needed in 1..8 * 1024 * 1024)
                if (needed > buffer.capacity()) buffer = ByteBuffer.allocateDirect(needed.toInt())
                buffer.clear()
                val size = input.readSampleData(buffer, 0)
                if (size < 0) break
                val flags = input.sampleFlags
                require(flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) == 0)
                input.advance()
                val next = input.sampleTime
                if (amr) {
                    val frames = AmrFrames.parse(buffer, size, profile.mime == MediaFormat.MIMETYPE_AUDIO_AMR_WB)
                    if (next > time) require(abs((next - time) - frames.size * 20_000L) < 3) { "Unsupported AMR packet duration" }
                    frames.forEachIndexed { index, frame ->
                        check()
                        append(time + index * 20_000L, time + (index + 1) * 20_000L, frame.offset, frame.size)
                    }
                } else {
                    if (next > time) require(abs((next - time) - frameUs) < 3) { "Unsupported audio packet duration" }
                    append(time, if (next > time) next else time + frameUs.toLong(), 0, size)
                }
            }
            require(plan.mapping.isNotEmpty()) { "Empty packet edit" }
            val duration = (plan.durationUs + 500) / 1000
            sink.finish(duration)
            return PacketEditResult(EditedAudio(target, AudioEncoding.duration(target, duration), profile.rate, profile.channels, profile.bitrate,
                plan.mapping.first().firstUs), plan.mapping, plan.mutedRanges)
        } finally { sink?.close(); input.release() }
    }
}
