package com.dimowner.audiorecorder.v2.audio

import android.app.Notification
import android.app.Service
import android.content.pm.ServiceInfo
import android.os.Build

/** AndroidX Core 1.18 ServiceCompat masks out mediaProcessing, turning it into type NONE. */
internal fun startMediaProcessingForeground(service: Service, id: Int, notification: Notification) {
    when {
        Build.VERSION.SDK_INT >= 35 -> service.startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        Build.VERSION.SDK_INT >= 29 -> service.startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else -> service.startForeground(id, notification)
    }
}
