package com.dimowner.audiorecorder.v2.audio

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingFinalizationLeaseTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun independentOperationsDoNotReleaseEachOthersCpuLock() {
        val first = recordingFinalizationLease(context)
        val firstLock = ShadowPowerManager.getLatestWakeLock()
        val second = recordingFinalizationLease(context)
        val secondLock = ShadowPowerManager.getLatestWakeLock()
        assertTrue(firstLock.isHeld)
        assertTrue(secondLock.isHeld)
        first.close()
        assertFalse(firstLock.isHeld)
        assertTrue(secondLock.isHeld)
        second.close()
        assertFalse(secondLock.isHeld)
    }

    @Test fun failedSaveReleasesCpuLock() {
        assertThrows(java.io.IOException::class.java) {
            recordingFinalizationLease(context).use { throw java.io.IOException("Disk full") }
        }
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test fun cancellationWhileSavingReleasesCpuLock() = runTest {
        val job = launch { recordingFinalizationLease(context).use { awaitCancellation() } }
        runCurrent()
        val lock = ShadowPowerManager.getLatestWakeLock()
        assertTrue(lock.isHeld)
        job.cancelAndJoin()
        assertFalse(lock.isHeld)
    }
}
