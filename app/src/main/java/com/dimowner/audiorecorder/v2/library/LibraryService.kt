package com.dimowner.audiorecorder.v2.library

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.HomeActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/** User-visible, bounded synchronization. Interrupted work resumes from the Room journal. */
@AndroidEntryPoint
class LibraryService : Service() {
    @Inject lateinit var library: LibraryRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var requested = false
    private var latestStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.library_title), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, HomeActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_audiotrack_64).setContentTitle(getString(R.string.library_syncing))
            .setContentIntent(open).setOngoing(true).setProgress(0, 0, true).build()
        try {
            ServiceCompat.startForeground(this, 1008, notification,
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        } catch (error: RuntimeException) {
            // Android may refuse promotion after the app leaves the foreground.
            // The journal and source remain intact for the next foreground launch.
            Timber.w(error, "Library foreground start refused; synchronization deferred")
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        requested = true
        if (job == null) job = scope.launch {
            try {
                do {
                    requested = false
                    kotlinx.coroutines.withContext(Dispatchers.IO) { library.refresh() }
                } while (requested)
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (error: Exception) {
                Timber.e(error, "Library synchronization stopped; journal retained")
            } finally {
                job = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(latestStartId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        private const val CHANNEL = "recording_library"
        fun request(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, LibraryService::class.java))
            true
        } catch (error: IllegalStateException) {
            Timber.w(error, "Library synchronization deferred until next foreground launch")
            false
        } catch (error: SecurityException) {
            Timber.w(error, "Library synchronization could not start")
            false
        }
    }
}
