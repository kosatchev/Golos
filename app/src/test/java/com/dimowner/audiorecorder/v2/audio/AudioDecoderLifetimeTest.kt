package com.dimowner.audiorecorder.v2.audio

import android.app.Application
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.dimowner.audiorecorder.audio.AudioDecoder
import com.dimowner.audiorecorder.audio.AudioDecodingListener
import io.mockk.*
import java.nio.ByteBuffer
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AudioDecoderLifetimeTest {
    @get:Rule val temporary = TemporaryFolder()
    private val listener = mockk<AudioDecodingListener>(relaxed = true)
    private val codec = mockk<MediaCodec>(relaxed = true)
    private val callbacks = mutableListOf<MediaCodec.Callback>()

    @Before fun setup() {
        mockkConstructor(MediaExtractor::class)
        mockkStatic(MediaCodec::class)
        val format = MediaFormat.createAudioFormat("audio/raw", 8000, 1)
            .apply { setLong(MediaFormat.KEY_DURATION, 1_000_000) }
        every { anyConstructed<MediaExtractor>().setDataSource(any<String>()) } just Runs
        every { anyConstructed<MediaExtractor>().trackCount } returns 1
        every { anyConstructed<MediaExtractor>().getTrackFormat(0) } returns format
        every { anyConstructed<MediaExtractor>().selectTrack(0) } just Runs
        every { anyConstructed<MediaExtractor>().release() } just Runs
        every { MediaCodec.createDecoderByType("audio/raw") } returns codec
        every { codec.setCallback(any()) } answers { callbacks += firstArg<MediaCodec.Callback>() }
        every { codec.getInputBuffer(0) } returns ByteBuffer.allocate(1024)
    }
    @After fun cleanup() = unmockkAll()
    private var fixtureId = 0
    private fun decode() = AudioDecoder.decode(temporary.newFile("fixture-${fixtureId++}.wav").path, listener)
    private fun codecFailure(): MediaCodec.CodecException = MediaCodec.CodecException::class.java
        .getDeclaredConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java)
        .apply { isAccessible = true }.newInstance(1100, 0, "Synthetic codec failure")

    private fun decodedPeaks(channels: Int, samples: ShortArray): IntArray {
        val format = MediaFormat.createAudioFormat("audio/raw", 8000, channels)
            .apply { setLong(MediaFormat.KEY_DURATION, 1_000_000) }
        every { anyConstructed<MediaExtractor>().getTrackFormat(0) } returns format
        val data = ByteBuffer.allocate(samples.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        samples.forEach { data.putShort(it) }
        every { codec.getOutputBuffer(0) } returns data
        val gains = slot<IntArray>()
        every { listener.onFinishProcessing(capture(gains), any()) } just Runs
        decode()
        callbacks.single().onOutputBufferAvailable(codec, 0,
            MediaCodec.BufferInfo().apply { set(0, data.capacity(), 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM) })
        return gains.captured
    }

    @Test fun oppositeStereoChannelsRetainTheirPeaksInFullAndPartialFrames() {
        val peaks = decodedPeaks(2, ShortArray(16002) { if (it % 2 == 0) 24000 else -24000 })
        assertTrue(peaks.size > 1)
        assertTrue(peaks.all { it == kotlin.math.sqrt(24000.0).toInt() })
    }
    @Test fun negativeOnlyMonoIncludesTheMinimumPcm16Sample() {
        assertArrayEquals(intArrayOf(181), decodedPeaks(1, shortArrayOf(Short.MIN_VALUE, -24000, 0)))
    }
    @Test fun silenceRemainsSilent() {
        assertArrayEquals(intArrayOf(0), decodedPeaks(2, shortArrayOf(0, 0)))
    }

    @Test fun rejectedInputReleasesExtractorBeforeReportingFailure() {
        every { anyConstructed<MediaExtractor>().trackCount } returns 0
        decode()
        verifyOrder { anyConstructed<MediaExtractor>().release(); listener.onError(any()) }
        verify(exactly = 0) { MediaCodec.createDecoderByType(any()) }
    }

    @Test fun failedCodecSetupReleasesBothResources() {
        every { codec.configure(any<MediaFormat>(), null, null, 0) } throws IllegalArgumentException("Unsupported format")
        decode()
        verifyOrder { codec.release(); anyConstructed<MediaExtractor>().release(); listener.onError(any()) }
    }

    @Test fun inputReadFailureCompletesOnceAndIgnoresLateCallbacks() {
        every { anyConstructed<MediaExtractor>().readSampleData(any(), any()) } throws IllegalArgumentException("Oversized packet")
        decode()
        val callback = callbacks.single()
        callback.onInputBufferAvailable(codec, 0)
        callback.onInputBufferAvailable(codec, 0)
        callback.onError(codec, codecFailure())
        verify(exactly = 1) { listener.onError(any()) }
        verify(exactly = 1) { codec.release() }
        verify(exactly = 1) { anyConstructed<MediaExtractor>().release() }
    }

    @Test fun cancellationClosesTheDecoderAndCompletesOnce() {
        every { listener.isCanceled() } returns true
        decode()
        callbacks.single().onInputBufferAvailable(codec, 0)
        callbacks.single().onInputBufferAvailable(codec, 0)
        verify(exactly = 1) { listener.onProcessingCancel() }
        verify(exactly = 0) { listener.onError(any()) }
        verify(exactly = 1) { codec.release() }
        verify(exactly = 1) { anyConstructed<MediaExtractor>().release() }
    }

    @Test fun codecFailureReleasesTheFirstAttemptBeforeStartingFallback() {
        val fallback = mockk<MediaCodec>(relaxed = true)
        every { MediaCodec.createDecoderByType("audio/raw") } returnsMany listOf(codec, fallback)
        every { fallback.setCallback(any()) } answers { callbacks += firstArg<MediaCodec.Callback>() }
        decode()
        val first = callbacks.single()
        first.onError(codec, codecFailure())
        verifyOrder { codec.release(); anyConstructed<MediaExtractor>().release(); fallback.start() }
        first.onInputBufferAvailable(codec, 0)
        callbacks.last().onError(fallback, codecFailure())
        verify(exactly = 1) { listener.onError(any()) }
        verify(exactly = 1) { codec.release() }
        verify(exactly = 1) { fallback.release() }
        verify(exactly = 2) { anyConstructed<MediaExtractor>().release() }
    }

    @Test fun successfulEosReleasesResourcesAndUsesOnlyThePublishedBufferRange() {
        val data = ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(Short.MAX_VALUE).putShort(0).putShort(0).putShort(Short.MAX_VALUE)
        every { codec.getOutputBuffer(0) } returns data
        decode()
        val info = MediaCodec.BufferInfo().apply { set(2, 4, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM) }
        callbacks.single().onOutputBufferAvailable(codec, 0, info)
        callbacks.single().onOutputBufferAvailable(codec, 0, info)
        verifyOrder { codec.release(); anyConstructed<MediaExtractor>().release(); listener.onFinishProcessing(match { it.contentEquals(intArrayOf(0)) }, 1_000_000) }
        verify(exactly = 1) { listener.onFinishProcessing(any(), any()) }
        verify(exactly = 0) { listener.onError(any()) }
    }

    private fun decodedPcm(encoding: Int, data: ByteBuffer, inputRate: Int = 8000, outputRate: Int = inputRate): IntArray {
        val format = MediaFormat.createAudioFormat("audio/raw", inputRate, 1).apply {
            setLong(MediaFormat.KEY_DURATION, 1_000_000); setInteger(MediaFormat.KEY_PCM_ENCODING, encoding)
        }
        every { anyConstructed<MediaExtractor>().getTrackFormat(0) } returns format
        every { codec.getOutputBuffer(0) } returns data
        val gains = slot<IntArray>()
        every { listener.onFinishProcessing(capture(gains), any()) } just Runs
        decode()
        val actualFormat = MediaFormat.createAudioFormat("audio/raw", outputRate, 1).apply {
            setInteger(MediaFormat.KEY_PCM_ENCODING, encoding)
        }
        val callback = callbacks.last()
        callback.onOutputFormatChanged(codec, actualFormat)
        callback.onOutputBufferAvailable(codec, 0, MediaCodec.BufferInfo().apply {
            set(0, data.capacity(), 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        })
        return gains.captured
    }

    @Test fun floatPcmUsesTheSameAmplitudeScaleAsPcm16() {
        val data = ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(0.25f).putFloat(-0.25f)
        assertArrayEquals(intArrayOf(90), decodedPcm(android.media.AudioFormat.ENCODING_PCM_FLOAT, data))
    }

    @Test fun unsignedPcm8UsesIts128SilenceOffset() {
        assertArrayEquals(intArrayOf(90), decodedPcm(android.media.AudioFormat.ENCODING_PCM_8BIT,
            ByteBuffer.wrap(byteArrayOf(128.toByte(), 160.toByte(), 96))))
    }

    @Test fun packedPcm24UsesWholeThreeByteSamples() {
        assertArrayEquals(intArrayOf(90), decodedPcm(android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED,
            ByteBuffer.wrap(byteArrayOf(0, 0, 32, 0, 0, (-32).toByte()))))
    }

    @Test fun pcm32UsesTheHigh16BitsOfEachSample() {
        val data = ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(536870912).putInt(-536870912)
        assertArrayEquals(intArrayOf(90), decodedPcm(android.media.AudioFormat.ENCODING_PCM_32BIT, data))
    }

    @Test fun nonFiniteFloatSamplesDoNotCreateFalsePeaks() {
        val data = ByteBuffer.allocate(12).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putFloat(Float.NaN).putFloat(Float.POSITIVE_INFINITY).putFloat(Float.NEGATIVE_INFINITY)
        assertArrayEquals(intArrayOf(0), decodedPcm(android.media.AudioFormat.ENCODING_PCM_FLOAT, data))
    }

    @Test fun floatSamplesOutsideThePcmRangeAreClippedBeforeDownsampling() {
        val data = ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(3f).putFloat(-3f)
        assertArrayEquals(intArrayOf(181), decodedPcm(android.media.AudioFormat.ENCODING_PCM_FLOAT, data))
    }

    @Test fun aDifferentOutputSampleRateKeepsTheSameWaveformSamplingGeometry() {
        fun pcm(samples: Int) = ByteBuffer.allocate(samples * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            repeat(samples) { putShort(8192) }
        }
        val nativeRate = decodedPcm(android.media.AudioFormat.ENCODING_PCM_16BIT, pcm(8000))
        val changedRate = decodedPcm(android.media.AudioFormat.ENCODING_PCM_16BIT, pcm(16000), outputRate = 16000)
        assertArrayEquals(nativeRate, changedRate)
    }

    @Test fun anUnsupportedOutputEncodingCompletesOnceAndReleasesResources() {
        decode()
        val callback = callbacks.single()
        val format = MediaFormat.createAudioFormat("audio/raw", 8000, 1).apply { setInteger(MediaFormat.KEY_PCM_ENCODING, -99) }
        callback.onOutputFormatChanged(codec, format)
        callback.onOutputBufferAvailable(codec, 0, MediaCodec.BufferInfo())
        verify(exactly = 1) { listener.onError(any()) }
        verify(exactly = 1) { codec.release() }
        verify(exactly = 0) { listener.onFinishProcessing(any(), any()) }
    }

}
