package com.dimowner.audiorecorder.v2.data.export

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.RecordFailure
import com.dimowner.audiorecorder.v2.data.RecordResult
import com.dimowner.audiorecorder.v2.library.LibraryRepository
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
class RecordSharingTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val library = mockk<LibraryRepository>()
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun cleanup() { Dispatchers.resetMain() }
    @Test fun batchChooserGrantsBothOpaqueDocumentUrisAndPreservesTheirIdentity() = runTest(dispatcher) {
        val paths = listOf("content://documents/a%2Fb", "content://documents/ёж")
        coEvery { library.shareSources(listOf(7, 9)) } returns paths.map { ShareSource(it, "Recording", "wav") }
        assertTrue(RecordSharing(context, library).share(listOf(7, 9)).isSuccess)
        val chooser = shadowOf(context as Application).nextStartedActivity
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(paths, (0 until send.clipData!!.itemCount).map { send.clipData!!.getItemAt(it).uri.toString() })
    }
    @Test fun revokedPermissionReturnsTypedFailureWithoutOpeningAChooser() = runTest(dispatcher) {
        coEvery { library.shareSources(any()) } throws SecurityException("revoked")
        val result = RecordSharing(context, library).open(7) as RecordResult.Failure
        assertEquals(RecordFailure.PERMISSION, result.reason)
        assertNull(shadowOf(context as Application).nextStartedActivity)
    }

    @Test fun singleRecordingChoosersUseContainerMimeTypesAndRetainUriGrants() = runTest(dispatcher) {
        val formats = mapOf("m4a" to "audio/mp4", "MP3" to "audio/mpeg", "3gp" to "audio/3gpp",
            "wav" to "audio/wav", "opus" to "audio/ogg", "flac" to "audio/flac", "unknown" to "audio/*")
        for ((format, mime) in formats) {
            val path = "content://documents/opaque-audio"
            coEvery { library.shareSources(listOf(7)) } returns listOf(ShareSource(path, "Recording", format))
            assertTrue(RecordSharing(context, library).share(listOf(7)).isSuccess)
            val chooser = shadowOf(context as Application).nextStartedActivity
            val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertEquals(mime, send.type)
            assertEquals(path, send.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM).toString())
            assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(path, send.clipData!!.getItemAt(0).uri.toString())
        }
    }
}
