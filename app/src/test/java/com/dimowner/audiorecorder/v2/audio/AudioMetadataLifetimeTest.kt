package com.dimowner.audiorecorder.v2.audio

import android.app.Application
import android.media.MediaExtractor
import android.media.MediaFormat
import com.dimowner.audiorecorder.audio.AudioDecoder
import io.mockk.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AudioMetadataLifetimeTest {
    @get:Rule val temporary = TemporaryFolder()
    @Before fun setup() {
        mockkConstructor(MediaExtractor::class)
        every { anyConstructed<MediaExtractor>().setDataSource(any<String>()) } just Runs
        every { anyConstructed<MediaExtractor>().release() } just Runs
        every { anyConstructed<MediaExtractor>().selectTrack(0) } just Runs
    }
    @After fun close() = unmockkAll()

    @Test fun successfulMetadataAndMimeReadsReleaseTheirExtractors() {
        val file = temporary.newFile("audio.wav")
        val format = MediaFormat.createAudioFormat("audio/raw", 8000, 1).apply { setLong(MediaFormat.KEY_DURATION, 1_000_000) }
        every { anyConstructed<MediaExtractor>().trackCount } returns 1
        every { anyConstructed<MediaExtractor>().getTrackFormat(0) } returns format
        assertEquals(1_000_000L, AudioDecoder.readRecordInfo(file).duration)
        assertEquals("audio/raw", AudioDecoder.readRecordMime(file))
        verify(exactly = 2) { anyConstructed<MediaExtractor>().release() }
    }

    @Test fun rejectedMetadataAndMimeReadsAlsoReleaseTheirExtractors() {
        val file = temporary.newFile("broken.wav")
        every { anyConstructed<MediaExtractor>().trackCount } returns 0
        assertEquals(0L, AudioDecoder.readRecordInfo(file).duration)
        assertEquals("audio/*", AudioDecoder.readRecordMime(file))
        verify(exactly = 2) { anyConstructed<MediaExtractor>().release() }
    }
}
