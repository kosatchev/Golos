package com.dimowner.audiorecorder.v2.notifications

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import timber.log.Timber

object NotificationUpdates {
    @JvmStatic
    fun post(context: Context, id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (denied: SecurityException) {
            // The permission can be revoked between checking it and posting.
            Timber.w(denied, "Notification permission revoked")
        }
    }
}
