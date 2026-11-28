package com.dimowner.audiorecorder.v2.editing

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sin

/** Real platform encoders/decoders: Robolectric cannot establish packet compatibility or audio quality. */
@RunWith(AndroidJUnit4::class)
class PacketAudioEditsInstrumentedTest {
    @Test fun aacCopiesUntouchedPacketsAndDecodesSilence() = verify(MediaFormat.MIMETYPE_AUDIO_AAC, 16000, 64000)
    @Test fun amrCopiesUntouchedPacketsAndDecodesSilence() = verify(MediaFormat.MIMETYPE_AUDIO_AMR_NB, 8000, 12200)
    @Test fun widebandAmrCopiesUntouchedPacketsAndDecodesSilence() = verify(MediaFormat.MIMETYPE_AUDIO_AMR_WB, 16000, 23850)
    @Test fun reencodingTrimsPrimingAndKeepsDocumentTimeAtTheAudiblePulse() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val profile = AudioExportProfile(MediaFormat.MIMETYPE_AUDIO_AAC, 16000, 1, 64000, "m4a", true)
        assumeTrue(profile.encoderAvailable())
        val directory = File(context.cacheDir, "encoding-timing-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        try {
            val marker = 11728 // 733 ms, deliberately different from the calibration pulse.
            val pcm = File(directory, "pulse.wav")
            RandomAccessFile(pcm, "rw").use { out ->
                WaveFile.header(out, WaveFile.pcmFormat(16000, 1), 32000)
                val bytes = ByteBuffer.allocate(32000).order(ByteOrder.LITTLE_ENDIAN)
                repeat(16000) { bytes.putShort(if (it == marker) 30000 else 0) }; out.write(bytes.array())
            }
            val encoded = File(directory, "encoded.m4a")
            val result = AudioEncoding.encode(pcm, encoded, profile, {})
            assertTrue("Encoded AAC duration: ${result.duration}", result.duration in 1000L..1300L)
            val decoded = AudioFileEditor().pcm(encoded, directory, result.duration, {})
            val info = WaveFile.inspect(decoded)!!
            var peak = 0; var peakAt = 0
            RandomAccessFile(decoded, "r").use { input ->
                input.seek(info.dataOffset)
                repeat((info.dataBytes / 2).toInt()) { frame ->
                    val value = abs(java.lang.Short.reverseBytes(input.readShort()).toInt())
                    if (value > peak) { peak = value; peakAt = frame }
                }
            }
            assertTrue("Encoder priming shifted the document: $peakAt vs $marker", abs(peakAt - marker) <= 2)
        } finally { directory.deleteRecursively() }
    }
    private fun verify(mime: String, rate: Int, bitrate: Int) {
        val profile = AudioExportProfile(mime, rate, 1, bitrate, if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) "m4a" else "3gp", true)
        assumeTrue(profile.encoderAvailable())
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val directory = File(context.cacheDir, "packet-edit-test-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        try {
            val pcm = File(directory, "tone.wav")
            RandomAccessFile(pcm, "rw").use { out ->
                WaveFile.header(out, WaveFile.pcmFormat(rate, 1), rate * 4L)
                val samples = ByteBuffer.allocate(rate * 4).order(ByteOrder.LITTLE_ENDIAN)
                repeat(rate * 2) { samples.putShort((sin(it * 2 * Math.PI * 440 / rate) * 12000).toInt().toShort()) }
                out.write(samples.array())
            }
            val source = File(directory, "source.${profile.extension}")
            val original = AudioEncoding.encode(pcm, source, profile, {})
            assertTrue("Encoded $mime duration: ${original.duration}", original.duration in 2000L..2300L)
            val segments = listOf(AudioSegment(0, original.duration)).level(750, 1250, LevelChange(mute = true, compatibleFrames = true))
            val result = try { PacketAudioEdits.render(source, directory, segments, original.duration, {}) }
                catch (failure: Exception) {
                    throw AssertionError("$mime input packets (time/bytes): ${packets(source).take(8).map { it.first to it.second.size }}", failure)
                }
            val before = packets(source); val after = packets(result.audio.file)
            assertEquals(before.size, after.size)
            for (i in before.indices) {
                val (time, bytes) = before[i]
                val end = before.getOrNull(i + 1)?.first ?: 2_000_000L
                if (time >= 0 && (end <= 750_000 || time >= 1_250_000)) assertArrayEquals("Untouched packet $i changed", bytes, after[i].second)
            }
            val decoded = AudioFileEditor().pcm(result.audio.file, directory, 2000, {})
            val info = WaveFile.inspect(decoded)!!
            RandomAccessFile(decoded, "r").use { input ->
                input.seek(info.dataOffset + info.rate * info.frameBytes * 900 / 1000)
                var peak = 0
                repeat(info.rate / 5) { peak = maxOf(peak, abs(java.lang.Short.reverseBytes(input.readShort()).toInt())) }
                assertTrue("Selected codec did not decode silence: $peak", peak < 300)
            }
        } finally { directory.deleteRecursively() }
    }
    private fun packets(file: File): List<Pair<Long, ByteArray>> {
        val input = MediaExtractor()
        try {
            input.setDataSource(file.path); input.selectTrack(0)
            val mime = input.getTrackFormat(0).getString(MediaFormat.KEY_MIME)
            val amr = mime == MediaFormat.MIMETYPE_AUDIO_AMR_NB || mime == MediaFormat.MIMETYPE_AUDIO_AMR_WB
            val result = mutableListOf<Pair<Long, ByteArray>>()
            val buffer = ByteBuffer.allocate(65536)
            while (input.sampleTrackIndex >= 0) {
                buffer.clear(); val n = input.readSampleData(buffer, 0); if (n < 0) break
                val frames = if (amr) AmrFrames.parse(buffer, n, mime == MediaFormat.MIMETYPE_AUDIO_AMR_WB)
                    else listOf(AmrFrames.Frame(0, n))
                frames.forEachIndexed { index, frame ->
                    val time = input.sampleTime + if (amr) index * 20_000L else 0
                    if (time >= 0) result += time to ByteArray(frame.size).also { buffer.position(frame.offset); buffer.get(it) }
                }
                input.advance()
            }
            return result
        } finally { input.release() }
    }
}
