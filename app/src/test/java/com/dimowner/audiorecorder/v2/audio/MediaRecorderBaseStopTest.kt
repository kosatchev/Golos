/*
 * Copyright 2026 Dmytro Ponomarenko
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.dimowner.audiorecorder.v2.audio

import android.app.Application
import android.content.Context
import android.media.MediaRecorder
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dimowner.audiorecorder.exception.RecordingException
import com.dimowner.audiorecorder.exception.RecordingStopFailedException
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.io.File

/**
 * Covers how [MediaRecorderBase] ends a recording it did not end itself: a failing
 * [MediaRecorder.stop], and the two callbacks the platform can raise mid-session.
 *
 * The platform reports a writer that could not finalise the output file as a plain
 * `RuntimeException("stop failed.")`. The call is reached from the main thread behind the stop
 * button, so it neither runs there - it is handed to [MediaRecorderBase.stopDispatcher] - nor
 * lets the failure escape: the outcome comes back as an event.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = MediaRecorderTestApplication::class, sdk = [36])
@OptIn(ExperimentalCoroutinesApi::class)
class MediaRecorderBaseStopTest {

    @get:Rule val folder = TemporaryFolder()

    private lateinit var outputFile: File

    /** The listeners [MediaRecorderBase] installs, so the tests can raise the callbacks. */
    private var infoListener: MediaRecorder.OnInfoListener? = null
    private var errorListener: MediaRecorder.OnErrorListener? = null

    /** Minimal concrete recorder: the format setup has no bearing on how a stop failure behaves. */
    private class TestRecorder(
        context: Context,
        scope: CoroutineScope,
        stopDispatcher: CoroutineDispatcher,
    ) : MediaRecorderBase(context, scope, stopDispatcher) {
        override fun configureRecorder(
            recorder: MediaRecorder,
            channelCount: Int,
            sampleRate: Int,
            bitrate: Int,
        ) = Unit
    }

    @Before
    fun setup() {
        outputFile = folder.newFile("record.m4a")
        mockkConstructor(MediaRecorder::class)
        every { anyConstructed<MediaRecorder>().setAudioSource(any()) } returns Unit
        every { anyConstructed<MediaRecorder>().setOutputFormat(any()) } returns Unit
        every { anyConstructed<MediaRecorder>().setAudioEncoder(any()) } returns Unit
        every { anyConstructed<MediaRecorder>().setMaxDuration(any()) } returns Unit
        every { anyConstructed<MediaRecorder>().setOutputFile(any<String>()) } returns Unit
        // Captured rather than ignored: finishStop() clears both listeners, so the argument is
        // nullable and the last value seen is what the recorder is actually running with.
        every { anyConstructed<MediaRecorder>().setOnInfoListener(any()) } answers {
            infoListener = firstArg<MediaRecorder.OnInfoListener?>()
        }
        every { anyConstructed<MediaRecorder>().setOnErrorListener(any()) } answers {
            errorListener = firstArg<MediaRecorder.OnErrorListener?>()
        }
        every { anyConstructed<MediaRecorder>().prepare() } returns Unit
        every { anyConstructed<MediaRecorder>().start() } returns Unit
        every { anyConstructed<MediaRecorder>().release() } returns Unit
        // Silence is valid captured audio. Sampling is advanced explicitly in progress tests.
        every { anyConstructed<MediaRecorder>().maxAmplitude } returns 0
    }

    @After
    fun tearDown() {
        infoListener = null
        errorListener = null
        unmockkConstructor(MediaRecorder::class)
    }

    @Test
    fun `stop failure is reported instead of crashing the caller`() = runTest {
        every { anyConstructed<MediaRecorder>().stop() } throws RuntimeException("stop failed.")
        val recorder = TestRecorder(
            ApplicationProvider.getApplicationContext(),
            this,
            UnconfinedTestDispatcher(testScheduler),
        )
        val events = collectEvents(recorder)

        assertTrue(startRecording(recorder))
        // The stop is accepted right away; whether the container closed is reported as an event,
        // because the caller is no longer around when the blocking stop() finishes.
        assertTrue(recorder.stopRecording())
        advanceUntilIdle()

        assertEquals(
            listOf(RecorderEvent.OnStartRecording::class, RecorderEvent.OnError::class),
            events.map { it::class },
        )
        val error = events.last() as RecorderEvent.OnError
        assertTrue(error.exception is RecordingStopFailedException)
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test
    fun `a clean stop still reports a normal stop`() = runTest {
        every { anyConstructed<MediaRecorder>().stop() } returns Unit
        val recorder = TestRecorder(
            ApplicationProvider.getApplicationContext(),
            this,
            UnconfinedTestDispatcher(testScheduler),
        )
        val events = collectEvents(recorder)

        assertTrue(startRecording(recorder))
        assertTrue(recorder.stopRecording())
        advanceUntilIdle()

        assertEquals(
            listOf(RecorderEvent.OnStartRecording, RecorderEvent.OnStopRecording),
            events,
        )
    }

    /**
     * A second stop after a failed one must stay silent: the recorder is already released, and a
     * repeated failure would send the service after a record it has already dealt with.
     */
    @Test
    fun `stopping again after a failure reports nothing`() = runTest {
        every { anyConstructed<MediaRecorder>().stop() } throws RuntimeException("stop failed.")
        val recorder = TestRecorder(
            ApplicationProvider.getApplicationContext(),
            this,
            UnconfinedTestDispatcher(testScheduler),
        )

        assertTrue(startRecording(recorder))
        recorder.stopRecording()
        advanceUntilIdle()

        val events = collectEvents(recorder)
        assertFalse(recorder.stopRecording())
        advanceUntilIdle()

        assertTrue(events.isEmpty())
    }

    /**
     * The ANR this guards against: MediaRecorder.stop() finalises the container through the media
     * server and blocks for as long as that takes, and the stop button reaches stopRecording() on
     * the main thread. Nothing native may run before stopRecording() has returned.
     */
    @Test
    fun `stop button does not run the blocking stop on the caller's thread`() = runTest {
        every { anyConstructed<MediaRecorder>().stop() } answers {
            assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        }
        // Standard, not unconfined: the teardown is queued rather than run eagerly, so what the
        // caller sees on return is exactly what the main thread would see.
        val recorder = TestRecorder(
            ApplicationProvider.getApplicationContext(),
            this,
            StandardTestDispatcher(testScheduler),
        )

        assertTrue(startRecording(recorder))
        assertTrue(recorder.stopRecording())

        val lock = ShadowPowerManager.getLatestWakeLock()
        assertTrue(lock.isHeld)
        verify(exactly = 0) { anyConstructed<MediaRecorder>().stop() }
        // The recorder still reports itself as stopped, which is what the caller acts on.
        assertFalse(recorder.isRecording)

        advanceUntilIdle()
        verify(exactly = 1) { anyConstructed<MediaRecorder>().stop() }
        assertFalse(lock.isHeld)
    }

    /**
     * A media server death or an encoder failure leaves the recorder silently dead: no more
     * audio, an unfinalised file, and a service that still believes it is recording. The
     * failure has to come back as one event, and only once the container has been closed - the
     * service saves the captured audio on the strength of it.
     */
    @Test
    fun `a runtime failure closes the container and reports a recording error`() = runTest {
        every { anyConstructed<MediaRecorder>().stop() } returns Unit
        val recorder = TestRecorder(
            ApplicationProvider.getApplicationContext(),
            this,
            UnconfinedTestDispatcher(testScheduler),
        )
        val events = collectEvents(recorder)

        assertTrue(startRecording(recorder))
        errorListener!!.onError(mockk(), MediaRecorder.MEDIA_ERROR_SERVER_DIED, 0)
        advanceUntilIdle()

        verify(exactly = 1) { anyConstructed<MediaRecorder>().stop() }
        assertEquals(
            listOf(RecorderEvent.OnStartRecording::class, RecorderEvent.OnError::class),
            events.map { it::class },
        )
        val error = events.last() as RecorderEvent.OnError
        assertTrue(error.exception is RecordingException)
        assertFalse(recorder.isRecording)
    }

    /**
     * When the stop that follows the failure cannot close the container either, the unfinalised
     * file is what the user is left with - and only [RecordingStopFailedException] sends the
     * service after it, so that has to win over the error the failure would have reported.
     */
    @Test
    fun `a runtime failure whose stop also fails reports the stop failure`() = runTest {
        every { anyConstructed<MediaRecorder>().stop() } throws RuntimeException("stop failed.")
        val recorder = TestRecorder(
            ApplicationProvider.getApplicationContext(),
            this,
            UnconfinedTestDispatcher(testScheduler),
        )
        val events = collectEvents(recorder)

        assertTrue(startRecording(recorder))
        errorListener!!.onError(mockk(), MediaRecorder.MEDIA_ERROR_SERVER_DIED, 0)
        advanceUntilIdle()

        val error = events.last() as RecorderEvent.OnError
        assertTrue(error.exception is RecordingStopFailedException)
    }

    /** A failure arriving after the recording was already torn down has nothing left to report. */
    @Test
    fun `a runtime failure after the recorder was released reports nothing`() = runTest {
        every { anyConstructed<MediaRecorder>().stop() } returns Unit
        val recorder = TestRecorder(
            ApplicationProvider.getApplicationContext(),
            this,
            UnconfinedTestDispatcher(testScheduler),
        )
        val listener = run {
            assertTrue(startRecording(recorder))
            errorListener!!
        }
        recorder.stopRecording()
        advanceUntilIdle()

        val events = collectEvents(recorder)
        listener.onError(mockk(), MediaRecorder.MEDIA_ERROR_SERVER_DIED, 0)
        advanceUntilIdle()

        assertTrue(events.isEmpty())
        verify(exactly = 1) { anyConstructed<MediaRecorder>().stop() }
    }

    /**
     * The MPEG-4 writer stops on its own once the output outgrows its 32-bit offsets, without
     * any file size limit having been set. Left unhandled the recorder is dead while the service
     * keeps counting, so it is treated as a max-duration hit and the session rolls over into the
     * next part.
     */
    @Test
    fun `the writer's own file size limit ends the recording like a max duration hit`() = runTest {
        every { anyConstructed<MediaRecorder>().stop() } returns Unit
        val recorder = TestRecorder(
            ApplicationProvider.getApplicationContext(),
            this,
            UnconfinedTestDispatcher(testScheduler),
        )
        val events = collectEvents(recorder)

        assertTrue(startRecording(recorder))
        infoListener!!.onInfo(mockk(), MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED, 0)
        advanceUntilIdle()

        assertEquals(
            listOf(RecorderEvent.OnStartRecording, RecorderEvent.OnMaxDurationReached),
            events,
        )
    }

    /**
     * stopRecording() returns before the blocking stop() has run, so the service can start the
     * next recording while the previous one is still being finalised. That teardown must release
     * its own instance only, not the sampling thread and timers the new recording now owns.
     */
    @Test
    fun `finalising the previous recording leaves a new one running`() = runTest {
        every { anyConstructed<MediaRecorder>().stop() } returns Unit
        val recorder = TestRecorder(
            ApplicationProvider.getApplicationContext(),
            this,
            StandardTestDispatcher(testScheduler),
        )

        assertTrue(startRecording(recorder))
        assertTrue(recorder.stopRecording())
        assertTrue(startRecording(recorder))
        advanceUntilIdle()

        verify(exactly = 1) { anyConstructed<MediaRecorder>().stop() }
        // No public state exposes the sampler, and with amplitudes at 0 it emits nothing either.
        val samplingThread = MediaRecorderBase::class.java.getDeclaredField("samplingThread")
            .apply { isAccessible = true }
            .get(recorder)
        assertNotNull("the old teardown stopped the new recording's sampler", samplingThread)

        recorder.stopRecording()
        advanceUntilIdle()
    }

    @Test
    fun `a delayed stop retains its original session after a new recording starts`() = runTest {
        every { anyConstructed<MediaRecorder>().stop() } returns Unit
        val recorder = TestRecorder(ApplicationProvider.getApplicationContext(), this, StandardTestDispatcher(testScheduler))
        val events = collectEvents(recorder)
        assertTrue(recorder.startRecording(outputFile, 1, 44100, 128000, 0, AudioInput.Mic(MediaRecorder.AudioSource.MIC), 11))
        assertTrue(recorder.stopRecording())
        assertTrue(recorder.startRecording(outputFile, 1, 44100, 128000, 0, AudioInput.Mic(MediaRecorder.AudioSource.MIC), 22))
        advanceUntilIdle()
        val stopped = events.filterIsInstance<RecorderEvent.Session>().filter { it.event == RecorderEvent.OnStopRecording }
        assertEquals(listOf(11L), stopped.map { it.id })
        recorder.stopRecording()
        advanceUntilIdle()
    }

    private fun tick(recorder: RecorderV2): Runnable = MediaRecorderBase::class.java
        .getDeclaredField("recordingTimeUpdateRunnable").apply { isAccessible = true }.get(recorder) as Runnable

    @Test fun initialSilenceStillReportsProgressAndAcceptsPauseAndResume() = runTest {
        every { anyConstructed<MediaRecorder>().pause() } returns Unit
        every { anyConstructed<MediaRecorder>().resume() } returns Unit
        every { anyConstructed<MediaRecorder>().stop() } returns Unit
        val recorder = TestRecorder(ApplicationProvider.getApplicationContext(), this, UnconfinedTestDispatcher(testScheduler))
        val events = collectEvents(recorder)
        try {
            assertTrue(startRecording(recorder))
            assertTrue(recorder.isRecording)
            val lock = MediaRecorderBase::class.java.getDeclaredField("progressLock").apply { isAccessible = true }.get(recorder)
            synchronized(requireNotNull(lock)) {
                (MediaRecorderBase::class.java.getDeclaredField("timerProgress").apply { isAccessible = true }
                    .get(recorder) as java.util.Timer).cancel()
                // Seed and consume the silent sample under one lock: an already running
                // TimerTask must not drain it between the manual amplitude and clock ticks.
                tick(recorder).run()
                MediaRecorderBase::class.java.getDeclaredField("updateTime").apply { isAccessible = true }
                    .setLong(recorder, android.os.SystemClock.elapsedRealtime() - 500)
                val generation = MediaRecorderBase::class.java.getDeclaredField("progressGeneration").apply { isAccessible = true }.getLong(recorder)
                MediaRecorderBase::class.java.getDeclaredMethod("readBufferedProgress", Long::class.javaPrimitiveType)
                    .apply { isAccessible = true }.invoke(recorder, generation)
            }
            runCurrent()
            assertTrue(events.filterIsInstance<RecorderEvent.OnRecordingProgress>().any {
                it.durationMills >= 500 && it.amplitude == 0
            })
            assertTrue(recorder.pauseRecording())
            assertTrue(recorder.isPaused)
            assertTrue(recorder.resumeRecording())
            assertFalse(recorder.isPaused)
            verify(exactly = 1) { anyConstructed<MediaRecorder>().pause() }
            verify(exactly = 1) { anyConstructed<MediaRecorder>().resume() }
        } finally { recorder.stopRecording(); advanceUntilIdle() }
    }

    @Test fun lateAmplitudeAfterStopCannotResurrectTheRecorder() = runTest {
        val entered = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        every { anyConstructed<MediaRecorder>().maxAmplitude } answers {
            entered.countDown()
            check(resume.await(5, java.util.concurrent.TimeUnit.SECONDS))
            100
        }
        every { anyConstructed<MediaRecorder>().stop() } returns Unit
        val recorder = TestRecorder(ApplicationProvider.getApplicationContext(), this, StandardTestDispatcher(testScheduler))
        assertTrue(startRecording(recorder))
        val thread = Thread { tick(recorder).run() }
        try {
            thread.start()
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(recorder.stopRecording())
            resume.countDown(); thread.join(5000)
            assertFalse(thread.isAlive)
            assertFalse(recorder.isRecording)
            every { anyConstructed<MediaRecorder>().maxAmplitude } returns 0
            assertTrue(startRecording(recorder))
        } finally {
            resume.countDown(); thread.join(5000)
            recorder.stopRecording(); advanceUntilIdle()
        }
    }

    @Test fun amplitudeFromAnOldRunCannotEnterTheNewRunsBuffer() = runTest {
        val entered = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        every { anyConstructed<MediaRecorder>().maxAmplitude } answers {
            entered.countDown()
            check(resume.await(5, java.util.concurrent.TimeUnit.SECONDS))
            100
        }
        every { anyConstructed<MediaRecorder>().stop() } returns Unit
        val recorder = TestRecorder(ApplicationProvider.getApplicationContext(), this, StandardTestDispatcher(testScheduler))
        assertTrue(startRecording(recorder))
        val thread = Thread { tick(recorder).run() }
        try {
            thread.start()
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(recorder.stopRecording())
            every { anyConstructed<MediaRecorder>().maxAmplitude } returns 0
            assertTrue(recorder.startRecording(outputFile, 1, 44100, 128000, 0,
                AudioInput.Mic(MediaRecorder.AudioSource.MIC), 2))
            resume.countDown(); thread.join(5000)
            assertFalse(thread.isAlive)
            assertTrue(recorder.isRecording)
            val buffer = MediaRecorderBase::class.java.getDeclaredField("amplitudesBuffer")
                .apply { isAccessible = true }.get(recorder) as com.dimowner.audiorecorder.IntArrayList
            assertEquals(0, buffer.size())
        } finally {
            resume.countDown(); thread.join(5000)
            recorder.stopRecording(); advanceUntilIdle()
        }
    }

    @Test fun aCancelledTimerCannotConsumeTheNextRunsClock() = runTest {
        every { anyConstructed<MediaRecorder>().stop() } returns Unit
        val recorder = TestRecorder(ApplicationProvider.getApplicationContext(), this, StandardTestDispatcher(testScheduler))
        val generation = MediaRecorderBase::class.java.getDeclaredField("progressGeneration").apply { isAccessible = true }
        val duration = MediaRecorderBase::class.java.getDeclaredField("durationMills").apply { isAccessible = true }
        try {
            assertTrue(startRecording(recorder))
            val previous = generation.getLong(recorder)
            recorder.stopRecording()
            assertTrue(startRecording(recorder))
            val lock = requireNotNull(MediaRecorderBase::class.java.getDeclaredField("progressLock").apply { isAccessible = true }.get(recorder))
            synchronized(lock) {
                (MediaRecorderBase::class.java.getDeclaredField("timerProgress").apply { isAccessible = true }
                    .get(recorder) as java.util.Timer).cancel()
                val updateTime = MediaRecorderBase::class.java.getDeclaredField("updateTime").apply { isAccessible = true }
                val anchor = android.os.SystemClock.elapsedRealtime() - 500
                updateTime.setLong(recorder, anchor)
                duration.setLong(recorder, 123)
                MediaRecorderBase::class.java.getDeclaredMethod("readBufferedProgress", Long::class.javaPrimitiveType)
                    .apply { isAccessible = true }.invoke(recorder, previous)
                assertEquals(123L, duration.getLong(recorder))
                assertEquals(anchor, updateTime.getLong(recorder))
            }
        } finally { recorder.stopRecording(); advanceUntilIdle() }
    }

    private fun startRecording(recorder: RecorderV2): Boolean = recorder.startRecording(
        outputFile = outputFile,
        channelCount = 1,
        sampleRate = 44100,
        bitrate = 128000,
        maxRecordingDurationMills = 0,
        audioInput = AudioInput.Mic(MediaRecorder.AudioSource.MIC),
    )

    private fun TestScope.collectEvents(recorder: RecorderV2): List<RecorderEvent> {
        val events = mutableListOf<RecorderEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            recorder.subscribeRecorderEvents().collect { events.add(it) }
        }
        return events
    }
}

class MediaRecorderTestApplication : Application() {
    override fun onTerminate() {
        // Do nothing - avoid application shutdown hooks in unit tests
    }
}
