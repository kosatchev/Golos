package com.dimowner.audiorecorder.v2.audio

import android.content.Intent
import com.dimowner.audiorecorder.v2.data.model.*
import com.dimowner.audiorecorder.v2.analytics.RecordingStartFailureReason
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class RecordingStartFailureTest {
    @Test fun insufficientDiskMustStopTheForegroundRecordingService() {
        val service = Robolectric.buildService(AudioRecordingService::class.java).get()
        service.ioDispatcher = Dispatchers.Unconfined
        service.recordingOwnership = RecordingOwnership()
        service.prefs = mockk(relaxed = true) {
            every { settingAudioSource } returns AudioSource.MIC
            every { settingRecordingFormat } returns RecordingFormat.Wav
            every { settingSampleRate } returns SampleRate.SR44100
            every { settingBitrate } returns BitRate.BR128
            every { settingChannelCount } returns ChannelCount.entries.first()
            every { settingNamingFormat } returns NameFormat.Timestamp
        }
        val recorder = mockk<RecorderV2>(relaxed = true) {
            every { subscribeRecorderEvents() } returns MutableSharedFlow<RecorderEvent>()
        }
        service.audioRecorderDelegate = mockk { every { provideAudioRecorder(any()) } returns recorder }
        service.audioPlayer = mockk(relaxed = true)
        service.recordsDataSource = mockk(relaxed = true)
        service.fileDataSource = mockk { every { getAvailableSpace() } returns 0L }
        service.library = mockk(relaxed = true)
        service.analyticsTracker = mockk(relaxed = true)
        try {
            service.onStartCommand(Intent().setAction("com.dimowner.audiorecorder.ACTION_START_RECORDING"), 0, 1)
            verify { service.analyticsTracker.trackRecordingStartFailed(match { it.reason == RecordingStartFailureReason.NOT_ENOUGH_SPACE }) }
            verify(exactly = 0) { recorder.startRecording(any(), any(), any(), any(), any(), any()) }
            assertTrue("Recording was rejected, but the foreground recording service was left running", shadowOf(service).isStoppedBySelf)
            assertFalse(service.recordingOwnership.active.value)
        } finally { service.onDestroy() }
    }
}
