package com.dimowner.audiorecorder.v2.notifications

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class NotificationUpdatesTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val notification get() = NotificationCompat.Builder(context, "processing-test")
        .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Processing").build()

    @Before fun prepare() {
        manager.cancelAll()
        manager.createNotificationChannel(NotificationChannel("processing-test", "Processing", NotificationManager.IMPORTANCE_LOW))
    }

    @Test fun deniedNotificationsDoNotInterruptBackgroundProcessing() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationUpdates.post(context, 901, notification)
        assertNull(shadowOf(manager).getNotification(901))
    }

    @Test fun grantedNotificationsPublishProgress() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationUpdates.post(context, 902, notification)
        assertNotNull(shadowOf(manager).getNotification(902))
    }
}
