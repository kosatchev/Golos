package com.dimowner.audiorecorder.v2.audio

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import androidx.core.content.ContextCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.*
import com.dimowner.audiorecorder.v2.data.model.AudioSource
import com.dimowner.audiorecorder.v2.data.model.RecordingFormat
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.editing.WaveFile
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import com.dimowner.audiorecorder.v2.library.ProcessingRecords
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class RecordingSessionServiceTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var service: AudioRecordingService
    private lateinit var db: AppDatabase
    private lateinit var prefs: PrefsV2Impl
    private lateinit var library: LibraryRepository
    private lateinit var recorder: RecorderV2
    private val events = MutableSharedFlow<RecorderEvent>(extraBufferCapacity = 32)
    private val started = mutableListOf<Long>()
    private var running = false

    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefs = PrefsV2Impl(context)
        prefs.fullPreferenceReset()
        prefs.settingRecordingFormat = RecordingFormat.Wav
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        library = LibraryRepository(context, db, prefs)
        val files = mockk<FileDataSource>(relaxed = true)
        every { files.getAvailableSpace() } returns 10_000_000L
        every { files.createRecordFile(any()) } answers {
            temporary.newFile("record-${started.size}.wav")
        }
        recorder = mockk(relaxed = true)
        every { recorder.subscribeRecorderEvents() } returns events
        every { recorder.isRecording } answers { running }
        every { recorder.startRecording(any(), any(), any(), any(), any(), any(), any()) } answers {
            val output = firstArg<File>()
            val session = lastArg<Long>()
            RandomAccessFile(output, "rw").use { out ->
                WaveFile.header(out, WaveFile.pcmFormat(8000, 1), 16000); out.write(ByteArray(16000))
            }
            started += session; running = true
            events.tryEmit(RecorderEvent.OnStartRecording.forSession(session))
            true
        }
        every { recorder.stopRecording() } answers { running = false; true }
        mockkConstructor(MediaExtractor::class)
        val audioFormat = MediaFormat.createAudioFormat("audio/raw", 8000, 1).apply {
            setLong(MediaFormat.KEY_DURATION, 1_000_000)
        }
        every { anyConstructed<MediaExtractor>().setDataSource(any<String>()) } just Runs
        every { anyConstructed<MediaExtractor>().trackCount } returns 1
        every { anyConstructed<MediaExtractor>().getTrackFormat(0) } returns audioFormat
        every { anyConstructed<MediaExtractor>().selectTrack(0) } just Runs
        every { anyConstructed<MediaExtractor>().release() } just Runs
        mockkStatic(ContextCompat::class)
        every { ContextCompat.startForegroundService(any(), any()) } just Runs
        service = Robolectric.buildService(AudioRecordingService::class.java).get()
        service.ioDispatcher = Dispatchers.Unconfined
        service.prefs = prefs
        service.library = library
        service.fileDataSource = files
        service.recordsDataSource = RecordsDataSourceImpl(prefs, db.recordDao(), files, BrokenRecordRestorer(), library)
        service.audioRecorderDelegate = mockk { every { provideAudioRecorder() } returns recorder }
        service.audioPlayer = mockk(relaxed = true)
        service.analyticsTracker = mockk(relaxed = true)
    }
    @After fun close() { service.onDestroy(); db.close(); unmockkAll() }
    private fun start() = service.onStartCommand(Intent().setAction("com.dimowner.audiorecorder.ACTION_START_RECORDING"), 0, started.size + 1)
    private fun finish(session: Long) = runBlocking { events.emit(RecorderEvent.OnStopRecording.forSession(session)) }

    @Test fun stopThenStartWaitsForFinalizationAndLateEventsCannotTouchTheNextSession() {
        start()
        val first = started.single()
        val firstRecord = prefs.recordedRecordId
        service.stopRecording()
        assertEquals(RecordingState.FINALIZING, service.recordingState.value.recordingState)
        start()
        assertEquals(listOf(first), started)
        assertEquals(firstRecord, prefs.recordedRecordId)
        finish(first)
        assertEquals(1000L, db.recordDao().getRecordById(firstRecord)!!.duration)
        start()
        assertEquals(2, started.size)
        val secondRecord = prefs.recordedRecordId
        finish(first)
        runBlocking { events.emit(RecorderEvent.OnError(com.dimowner.audiorecorder.exception.RecordingStopFailedException()).forSession(first)) }
        assertEquals(secondRecord, prefs.recordedRecordId)
        assertTrue(running)
        assertEquals(0L, db.recordDao().getRecordById(secondRecord)!!.duration)
    }

    @Test fun refusedWaveformStartCannotLeaveAFinalizedRecordingProtected() {
        every { ContextCompat.startForegroundService(any(), any()) } throws IllegalStateException("Foreground start refused")
        start()
        val id = prefs.recordedRecordId
        service.stopRecording(); finish(started.single())
        assertEquals(1000L, db.recordDao().getRecordById(id)!!.duration)
        val owner = LibraryRepository::class.java.getDeclaredField("processing").apply { isAccessible = true }.get(library) as ProcessingRecords
        assertFalse(id in owner.ids)
        assertEquals(-1L, prefs.recordedRecordId)
    }

    @Test
    @Config(sdk = [30])
    fun systemAudioWithoutFreshConsentNeverStartsAMicrophoneRecording() {
        prefs.settingAudioSource = AudioSource.SYSTEM_AUDIO
        start()
        assertTrue(started.isEmpty())
        assertTrue(db.recordDao().getAllRecords().isEmpty())
        assertTrue(shadowOf(service).isStoppedBySelf)
        verify(exactly = 0) { recorder.startRecording(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun stopDuringQueuedStartupNeverOpensTheRecorder() = kotlinx.coroutines.test.runTest {
        service.ioDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        start()
        service.stopRecording()
        testScheduler.runCurrent()
        assertTrue(started.isEmpty())
        assertTrue(db.recordDao().getAllRecords().isEmpty())
        assertEquals(-1L, prefs.recordedRecordId)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test fun maxDurationFinishesItsOwnPartAndKeepsTheNextSessionSubscribed() {
        start()
        val firstSession = started.single()
        val firstRecord = prefs.recordedRecordId
        val base = prefs.recordedRecordBaseName
        running = false
        runBlocking { events.emit(RecorderEvent.OnMaxDurationReached.forSession(firstSession)) }
        assertEquals(2, started.size)
        assertNotEquals(firstRecord, prefs.recordedRecordId)
        assertEquals(1000L, db.recordDao().getRecordById(firstRecord)!!.duration)
        assertEquals("${base}_1", db.recordDao().getRecordById(firstRecord)!!.name)
        assertEquals(2, prefs.recordedRecordPartCounter)
        assertEquals(RecordingState.STARTED, service.recordingState.value.recordingState)
        service.stopRecording(); finish(started.last())
        assertEquals(-1L, prefs.recordedRecordId)
        assertTrue(db.recordDao().getAllRecords().all { it.duration == 1000L })
    }

    @Test
    @Config(sdk = [30])
    fun projectionRevocationStopsTheNextPartButAnOldProjectionCannotStopANewRecording() {
        prefs.settingAudioSource = AudioSource.SYSTEM_AUDIO
        val manager = mockk<MediaProjectionManager>()
        val projection = mockk<MediaProjection>(relaxed = true)
        val callbacks = mutableListOf<MediaProjection.Callback>()
        every { projection.registerCallback(capture(callbacks), any()) } just Runs
        every { manager.getMediaProjection(any(), any()) } returns projection
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowContextImpl>(service.baseContext)
            .setSystemService(Context.MEDIA_PROJECTION_SERVICE, manager)
        fun startWithConsent() = service.onStartCommand(Intent()
            .setAction("com.dimowner.audiorecorder.ACTION_START_RECORDING")
            .putExtra("extra_projection_result_code", android.app.Activity.RESULT_OK)
            .putExtra("extra_projection_data", Intent()), 0, started.size + 1)
        startWithConsent()
        val original = started.single()
        running = false
        runBlocking { events.emit(RecorderEvent.OnMaxDurationReached.forSession(original)) }
        assertEquals(2, started.size)
        callbacks.single().onStop()
        assertFalse(running)
        assertEquals(RecordingState.FINALIZING, service.recordingState.value.recordingState)
        finish(started.last())

        every { manager.getMediaProjection(any(), any()) } returns mockk(relaxed = true)
        startWithConsent()
        assertEquals(3, started.size)
        callbacks.single().onStop()
        assertTrue(running)
        assertEquals(RecordingState.STARTED, service.recordingState.value.recordingState)
    }
}
