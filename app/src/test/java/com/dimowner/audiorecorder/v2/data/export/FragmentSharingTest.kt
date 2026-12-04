package com.dimowner.audiorecorder.v2.data.export

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.editing.AudioEditSource
import com.dimowner.audiorecorder.v2.transcription.SpeechToken
import com.dimowner.audiorecorder.v2.transcription.TimedTranscript
import io.mockk.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class FragmentSharingTest {
    private val library = mockk<com.dimowner.audiorecorder.v2.library.LibraryRepository>(relaxed = true)
    private val share get() = FragmentSharing(ApplicationProvider.getApplicationContext(), library)
    private fun request(token: String) = FragmentShareRequest(AudioEditSource(1, "a".repeat(64), 1, 1000),
        0, 1000, textOnly = true, token = token)
    private fun ready(share: FragmentSharing, token: String) = runBlocking {
        val document = TimedTranscript(text = "Text", sourceHash = "a".repeat(64), durationMs = 1000,
            engineId = "test", completedSamples = 16000, tokens = listOf(SpeechToken(1, "▁Text", 100, 500)))
        coEvery { library.prepareFragment(any(), any(), false, any()) } returns FragmentSource("Fixture", null, document)
        share.request(request(token))
        share.prepare(request(token))
        assertNotNull(share.state.value.intent)
    }
    @Test fun cancellingShareIgnoresLateFailure() {
        val share = share
        share.request(request("old")); assertTrue(share.state.value.busy)
        share.cancelPending(); share.failed("old")
        assertEquals(FragmentShareState(), share.state.value)
    }
    @Test fun staleFailureCannotChangeANewerRequest() {
        val share = share
        share.request(request("old")); share.cancelPending(); share.request(request("new"))
        val expected = share.state.value
        share.failed("old")
        assertEquals(expected, share.state.value)
    }
    @Test fun preparationFailureStillAppearsAndCanBeDismissed() {
        val share = share
        share.request(request("failed")); share.failed("failed")
        assertTrue(share.state.value.error.isNotEmpty())
        assertNotNull(share.take("failed")); assertEquals(FragmentShareState(), share.state.value)
        share.failed("failed"); assertEquals(FragmentShareState(), share.state.value)
    }
    @Test fun chooserFailureRetainsItsOwnershipAfterTakingTheIntent() {
        val share = share
        ready(share, "delivery")
        assertNotNull(share.take("delivery")?.intent)
        assertNull(share.take("delivery"))
        share.deliveryFailed("delivery")
        assertTrue(share.state.value.error.isNotEmpty())
        share.take("delivery"); assertEquals(FragmentShareState(), share.state.value)
    }
    @Test fun chooserResultCannotOverwriteCancellationOrANewerRequest() {
        val share = share
        ready(share, "old")
        share.take("old"); share.cancelPending(); share.deliveryFailed("old")
        assertEquals(FragmentShareState(), share.state.value)
        share.request(request("new")); val expected = share.state.value
        share.deliveryFailed("old"); share.delivered("old"); share.failed("old")
        assertEquals(expected, share.state.value)
    }
    @Test fun deliveredAndDuplicatePreparationCannotDeleteOrReopenAResult() = runBlocking {
        val share = share
        ready(share, "done")
        share.prepare(request("done"))
        assertNotNull(share.state.value.intent)
        share.take("done"); share.delivered("done")
        assertEquals(FragmentShareState(), share.state.value)
        share.deliveryFailed("done"); share.failed("done")
        assertEquals(FragmentShareState(), share.state.value)
        coVerify(exactly = 1) { library.prepareFragment(any(), any(), false, any()) }
    }
}
