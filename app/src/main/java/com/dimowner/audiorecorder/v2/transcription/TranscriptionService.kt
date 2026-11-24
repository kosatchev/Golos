package com.dimowner.audiorecorder.v2.transcription

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.HomeActivity
import com.dimowner.audiorecorder.v2.audio.startMediaProcessingForeground
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import javax.inject.Inject

@AndroidEntryPoint
class TranscriptionService : Service() {
    @Inject lateinit var repository: TranscriptionRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private var requested = false
    private var startId = 0
    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(progress: Float?, speed: Double? = null): android.app.Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, HomeActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val cancel = PendingIntent.getService(this, 1, Intent(this, TranscriptionService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_audiotrack_64)
            .setContentTitle(getString(R.string.transcription_notification)).setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentText(if (progress == null) getString(R.string.transcription_preparing) else getString(
                R.string.transcription_notification_progress,
                (progress * 100).toInt().coerceIn(0, 100),
                formatRecognitionSpeed(speed, resources.configuration.locales[0]),
            ))
            .setProgress(100, ((progress ?: 0f) * 100).toInt(), progress == null)
            .addAction(0, getString(R.string.transcription_cancel_all), cancel).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        this.startId = startId
        repository.diagnostics.event("service onStartCommand startId=$startId")
        if (intent?.action == CANCEL) {
            scope.launch(Dispatchers.IO) { repository.cancelAll(); if (worker == null) stopSelf() }
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.transcription_title), NotificationManager.IMPORTANCE_LOW))
        try {
            startMediaProcessingForeground(this, NOTIFICATION, notification(null))
        } catch (error: RuntimeException) {
            scope.launch(Dispatchers.IO) { repository.startFailed(error); stopSelfResult(startId) }
            return START_NOT_STICKY
        }
        repository.serviceReady.value = true
        repository.diagnostics.event("foreground ready; sdk=${Build.VERSION.SDK_INT}; type=${if (Build.VERSION.SDK_INT >= 29) foregroundServiceType else 0}; notifications=${androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()}; channelImportance=${manager.getNotificationChannel(CHANNEL)?.importance}")
        requested = true
        if (worker == null) worker = scope.launch {
            val observer = launch {
                combine(repository.statuses, repository.recognitionSpeed, ::transcriptionNotificationState)
                    .conflate().collect { state ->
                        if (state != null) {
                            try { manager.notify(NOTIFICATION, notification(state.progress, state.speed)) }
                            catch (_: SecurityException) { /* Foreground processing remains visible in Android's task manager. */ }
                        }
                        // Keep the latest pending update instead of dropping a checkpoint near a callback.
                        delay(500)
                    }
            }
            try {
                do { requested = false; withContext(Dispatchers.IO) { repository.processQueue() } } while (requested)
            } catch (cancel: CancellationException) { throw cancel
            } catch (error: Exception) { timber.log.Timber.e(error, "Transcription queue interrupted")
            } finally {
                observer.cancel()
                worker = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(this@TranscriptionService.startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) { repository.interrupt(); scope.cancel(); stopSelf() }
    override fun onDestroy() { repository.serviceReady.value = false; repository.interrupt(); scope.cancel(); super.onDestroy() }

    companion object {
        private const val CHANNEL = "transcription"
        private const val NOTIFICATION = 1010
        private const val CANCEL = "cancel_transcription_queue"
        fun request(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, TranscriptionService::class.java)); true
        } catch (error: RuntimeException) { timber.log.Timber.w(error); false }
    }
}
