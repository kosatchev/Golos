package com.dimowner.audiorecorder.v2.editing

import android.app.Application
import android.content.Intent
import android.os.Parcel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.transcription.TranscriptionRepository
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AudioEditSubmissionTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val source = AudioEditSource(7, "a".repeat(64), 11, 3000)
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun cleanup() { unmockkAll(); Dispatchers.resetMain() }

    @Test fun foregroundRequestCarriesTheDraftSourceAcrossParcelSerialization() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AudioEditService.request(app, source, 500, AudioEditAction.KEEP_RANGE, end = 2500)
        val request = requireNotNull(shadowOf(app).nextStartedService)
        val parcel = Parcel.obtain()
        try {
            request.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            val restored = Intent.CREATOR.createFromParcel(parcel).apply { setExtrasClassLoader(AudioEditSource::class.java.classLoader) }
            @Suppress("DEPRECATION")
            val identity = restored.getParcelableExtra<AudioEditSource>(AudioEditService.SOURCE)
            assertEquals(source, identity)
            assertEquals(500L, restored.getLongExtra("at", -1))
            assertEquals(2500L, restored.getLongExtra("end", -1))
        } finally { parcel.recycle() }
    }

    @Test fun queuedSaveKeepsTheEditorIdentityAndUsesItsStableIdAfterPreparation() = runTest(dispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = mockk<AppDatabase>() // A stale path must never be resolved to a different record.
        val speech = mockk<TranscriptionRepository>()
        val submitted = CompletableDeferred<AudioEditSource>()
        val preparation = CompletableDeferred<Unit>()
        val status = AudioEditStatus()
        val vm = AudioEditViewModel(app, status, db, speech, SavedStateHandle())
        coEvery { speech.cancel(source.recordId) } just Runs
        mockkObject(AudioEditService.Companion)
        every { AudioEditService.request(app, any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            submitted.complete(secondArg())
            android.content.ComponentName(app, AudioEditService::class.java)
        }
        try {
            vm.start(source, 500, AudioEditAction.KEEP_RANGE, end = 2500, prepare = { preparation.await() })
            assertFalse(submitted.isCompleted)
            preparation.complete(Unit)
            assertEquals(source, submitted.await())
            coVerify(exactly = 1) { speech.cancel(source.recordId) }
            verify(exactly = 0) { db.recordDao() }
        } finally { vm.viewModelScope.cancel() }
    }
}
