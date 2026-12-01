package com.dimowner.audiorecorder.v2.data.export

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.app.ExportPermissionActivity
import com.dimowner.audiorecorder.v2.audio.AudioExportService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ExportPermissionTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private fun permissionIntent() = Intent(app, ExportPermissionActivity::class.java)
        .putExtra(AudioExportService.IDS, longArrayOf(7, 9))

    @Test fun legacyExportRequestsPermissionBeforeStartingAService() {
        shadowOf(app).denyPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        AudioExportService.request(app, arrayListOf(7, 9, 7))
        val activity = shadowOf(app).nextStartedActivity
        assertEquals(ExportPermissionActivity::class.java.name, activity.component!!.className)
        assertArrayEquals(longArrayOf(7, 9), activity.getLongArrayExtra(AudioExportService.IDS))
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun preGrantedPermissionStartsTheExportDirectly() {
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        AudioExportService.request(app, arrayListOf(7, 9))
        assertNull(shadowOf(app).nextStartedActivity)
        assertArrayEquals(longArrayOf(7, 9), shadowOf(app).nextStartedService.getLongArrayExtra(AudioExportService.IDS))
    }

    @Test @Config(sdk = [29]) fun scopedStorageExportNeedsNoLegacyPermission() {
        shadowOf(app).denyPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        AudioExportService.request(app, 7)
        assertNull(shadowOf(app).nextStartedActivity)
        assertArrayEquals(longArrayOf(7), shadowOf(app).nextStartedService.getLongArrayExtra(AudioExportService.IDS))
    }

    @Test fun grantingPermissionAfterRecreationExportsTheSubmittedIdsOnce() {
        shadowOf(app).denyPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val original = Robolectric.buildActivity(ExportPermissionActivity::class.java, permissionIntent()).setup()
        val request = shadowOf(original.get()).lastRequestedPermission
        assertArrayEquals(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), request.requestedPermissions)
        val saved = Bundle()
        original.pause().saveInstanceState(saved).stop().destroy()
        val restored = Robolectric.buildActivity(ExportPermissionActivity::class.java, permissionIntent())
            .create(saved).start().resume().visible()
        try {
            assertNull(shadowOf(restored.get()).lastRequestedPermission)
            shadowOf(app).grantPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            restored.get().onRequestPermissionsResult(request.requestCode,
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), intArrayOf(PackageManager.PERMISSION_GRANTED))
            shadowOf(Looper.getMainLooper()).idle()
            val started = shadowOf(app).nextStartedService
            assertArrayEquals(longArrayOf(7, 9), started.getLongArrayExtra(AudioExportService.IDS))
            assertNull(shadowOf(app).nextStartedService)
            assertTrue(restored.get().isFinishing)
        } finally { restored.pause().stop().destroy() }
    }

    @Test fun denyingPermissionFinishesWithoutExporting() {
        shadowOf(app).denyPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val controller = Robolectric.buildActivity(ExportPermissionActivity::class.java, permissionIntent()).setup()
        try {
            val activity = controller.get()
            val request = shadowOf(activity).lastRequestedPermission
            activity.onRequestPermissionsResult(request.requestCode,
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), intArrayOf(PackageManager.PERMISSION_DENIED))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(activity.isFinishing)
            assertNull(shadowOf(app).nextStartedService)
        } finally { controller.pause().stop().destroy() }
    }
}
