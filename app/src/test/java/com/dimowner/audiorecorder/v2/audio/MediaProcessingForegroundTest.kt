package com.dimowner.audiorecorder.v2.audio

import android.app.Notification
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.editing.AudioEditService
import com.dimowner.audiorecorder.v2.transcription.TranscriptionService
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28])
class MediaProcessingForegroundTest {
    @Test
    @Config(sdk = [35, 36])
    fun mediaProcessingBitReachesPlatformWithoutCompatMasking() {
        val service = mockk<Service>(relaxed = true)
        val notification = mockk<Notification>()
        startMediaProcessingForeground(service, 1010, notification)
        verify(exactly = 1) { service.startForeground(1010, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING) }
        verify(exactly = 0) { service.startForeground(any(), any(), 0) }
    }

    @Test
    @Config(sdk = [34])
    fun android14UsesDeclaredDataSyncType() {
        val service = mockk<Service>(relaxed = true)
        val notification = mockk<Notification>()
        startMediaProcessingForeground(service, 1011, notification)
        verify(exactly = 1) { service.startForeground(1011, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
    }

    @Test fun android9UsesLegacyPlatformOverload() {
        val service = mockk<Service>(relaxed = true)
        val notification = mockk<Notification>()
        startMediaProcessingForeground(service, 1010, notification)
        verify(exactly = 1) { service.startForeground(1010, notification) }
    }

    @Test
    @Config(sdk = [35])
    fun bothServicesDeclareProcessingTypeAndPermissionInMergedManifest() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (service in listOf(TranscriptionService::class.java, AudioEditService::class.java)) {
            val info = context.packageManager.getServiceInfo(ComponentName(context, service), 0)
            assertTrue(info.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING != 0)
            assertTrue(info.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC != 0)
        }
        val permissions = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions
        assertTrue(permissions?.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING") == true)
    }
}
