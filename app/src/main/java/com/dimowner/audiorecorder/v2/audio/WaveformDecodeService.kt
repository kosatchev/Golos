/*
 * Copyright 2021 Dmytro Ponomarenko
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.dimowner.audiorecorder.v2.audio

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
import android.graphics.Color
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.dimowner.audiorecorder.AppConstants
import com.dimowner.audiorecorder.AppConstants.DECODE_DURATION
import com.dimowner.audiorecorder.AppConstants.PENDING_INTENT_FLAGS
import com.dimowner.audiorecorder.BackgroundQueue
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.HomeActivity
import com.dimowner.audiorecorder.audio.AudioDecodingListener
import com.dimowner.audiorecorder.audio.AudioWaveformVisualization
import com.dimowner.audiorecorder.util.isUsingNightModeResources
import com.dimowner.audiorecorder.v2.di.qualifiers.IoDispatcher
import com.dimowner.audiorecorder.v2.di.qualifiers.MainDispatcher
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject

/**
 * Created on 02.02.2021.
 * @author Dimowner
 */
@AndroidEntryPoint
class WaveformDecodeService : Service() {

    companion object {
        private const val CHANNEL_NAME = "Default"
        private const val CHANNEL_ID = "com.dimowner.audiorecorder.Decode.Notification"
        const val ACTION_START_DECODING_SERVICE = "ACTION_START_DECODING_SERVICE"
        const val ACTION_STOP_DECODING_SERVICE = "ACTION_STOP_DECODING_SERVICE"
        const val ACTION_CANCEL_DECODE = "ACTION_CANCEL_DECODE"
        const val EXTRAS_KEY_DECODE_INFO = "key_decode_info"
        const val EXTRAS_KEY_DECODE_RECORD_DURATION = "key_decode_decode_record_duration"
        const val EXTRAS_KEY_DECODE_RECORD_PATH = "key_decode_decode_record_path"
        private const val NOTIF_ID = 104

        fun request(context: Context, recordId: Long, path: String, durationMills: Long): Boolean {
            val intent = Intent(context, WaveformDecodeService::class.java)
            intent.action = ACTION_START_DECODING_SERVICE
            intent.putExtra(EXTRAS_KEY_DECODE_INFO, recordId)
            intent.putExtra(EXTRAS_KEY_DECODE_RECORD_PATH, path)
            intent.putExtra(EXTRAS_KEY_DECODE_RECORD_DURATION, durationMills)
            return startWaveformDecodeService(context, intent)
        }

        /**
         * The service promotes itself to foreground in [onStartCommand], so it has to be started
         * with startForegroundService(). A plain startService() does not reserve a foreground
         * service start allowance: the system re-evaluates it when startForeground() is finally
         * called on the main thread, and by then the app may have left the foreground (the
         * recording service that requested decoding stops right after the request), which makes
         * startForeground() throw ForegroundServiceStartNotAllowedException.
         *
         * Starting from the background is still not always permitted, so a failed start is logged
         * and swallowed instead of crashing — records keep the waveform captured while recording.
         */
        private fun startWaveformDecodeService(context: Context, intent: Intent): Boolean =
            try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Exception) {
                Timber.e(e, "Failed to start WaveformDecodeService as a foreground service")
                false
            }
    }

    @Inject lateinit var library: com.dimowner.audiorecorder.v2.library.LibraryRepository

    @Inject
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    @Inject
    @MainDispatcher
    lateinit var mainDispatcher: CoroutineDispatcher

    private val serviceJob = SupervisorJob()
    private val serviceScope by lazy { CoroutineScope(ioDispatcher + serviceJob) }

    private var decodeListener: WaveformDecodeServiceListener? = null
    private val binder = LocalBinder()

    lateinit var notificationManager: NotificationManagerCompat
    lateinit var contentPendingIntent: PendingIntent
    private var decodeProgress = 0
    private var notifiedProgress = -1
    lateinit var processingTasks: BackgroundQueue
    lateinit var waveformVisualization: AudioWaveformVisualization
    @Volatile private var isCancel = false
    @Volatile private var cancelGeneration = 0L
    private val libraryReads = java.util.concurrent.ConcurrentHashMap<Long, java.io.Closeable>()
    private var isForegroundStarted = false

    override fun onBind(intent: Intent): IBinder? {
        return binder
    }

    override fun onCreate() {
        super.onCreate()
        processingTasks = BackgroundQueue("WaveformDecoder")
        waveformVisualization = AudioWaveformVisualization(processingTasks)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            val action = intent.action
            if (action != null && action.isNotEmpty()) {
                when (action) {
                    ACTION_START_DECODING_SERVICE -> {
                        val recordId = intent.getLongExtra(EXTRAS_KEY_DECODE_INFO, -1)
                        val path = intent.getStringExtra(EXTRAS_KEY_DECODE_RECORD_PATH)
                        if (path != null && recordId >= 0) {
                            startDecodeV2(recordId)
                        } else {
                            //Nothing to decode. The service is started with startForegroundService(),
                            //so it has to be stopped instead of staying alive without a notification.
                            stopService()
                        }
                    }
                    ACTION_STOP_DECODING_SERVICE -> { cancelGeneration++; isCancel = true; stopService() }
                    ACTION_CANCEL_DECODE -> {
                        cancelGeneration++
                        isCancel = true
                        stopService()
                    }
                }
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        super.onDestroy()
        isCancel = true
        libraryReads.values.forEach { it.close() }
        libraryReads.clear()
        cancelGeneration++
        serviceJob.cancel()
        processingTasks.close()
    }

    private fun startDecodeV2(recordId: Long) {
        val lease = library.processing(recordId)
        if (libraryReads.putIfAbsent(recordId, lease) != null) { lease.close(); return }
        val generation = cancelGeneration
        isCancel = false
        if (!startNotification()) {
            libraryReads.remove(recordId)?.close()
            cancelGeneration++; isCancel = true; stopService()
            return
        }
        val completed = java.util.concurrent.atomic.AtomicBoolean()
        fun finish(data: IntArray = intArrayOf(), source: com.dimowner.audiorecorder.v2.library.WaveformSource? = null,
            canceled: Boolean = false) {
            if (!completed.compareAndSet(false, true)) return
            serviceScope.launch {
                var saved = false
                try {
                    if (source != null && !isCancel && generation == cancelGeneration)
                        saved = library.saveWaveform(source, data)
                } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
                } catch (failure: Exception) { Timber.w(failure, "Waveform publication failed")
                } finally {
                    withContext(kotlinx.coroutines.NonCancellable + mainDispatcher) {
                        try {
                            if (canceled) Toast.makeText(applicationContext, R.string.processing_canceled, Toast.LENGTH_LONG).show()
                            decodeListener?.onFinishProcessing(recordId, if (saved) data else intArrayOf())
                        }
                        finally { finishLibraryRead(recordId); stopService() }
                    }
                }
            }
        }
        serviceScope.launch {
            try {
                // Resolve the current location by ID after any transfer or rename has completed.
                val source = library.prepareWaveform(recordId)
                if (source == null || source.duration >= DECODE_DURATION || isCancel || generation != cancelGeneration) {
                    finish(); return@launch
                }
                var prevTime = 0L
                waveformVisualization.decodeRecordWaveform(source.audioPath, object : AudioDecodingListener {
                    override fun isCanceled() = isCancel || generation != cancelGeneration
                    override fun onStartProcessing(duration: Long, channelsCount: Int, sampleRate: Int) {
                        decodeListener?.onStartProcessing()
                    }
                    override fun onProcessingProgress(percent: Int) {
                        val now = System.currentTimeMillis()
                        if (percent == 100 || now > prevTime + 200) { updateNotification(percent); prevTime = now }
                    }
                    override fun onProcessingCancel() = finish(canceled = true)
                    override fun onFinishProcessing(data: IntArray, duration: Long) = finish(data, source)
                    override fun onError(exception: Exception) { Timber.w(exception); finish() }
                }, applicationContext)
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (failure: Exception) { Timber.w(failure); finish() }
        }
    }

    /**
     * Promotes the service before accepting decoder work. A refused promotion stops the service
     * and releases every processing lease instead of leaving an unpromoted foreground start.
     */
    @SuppressLint("WrongConstant")
    private fun startNotification(): Boolean {
        notificationManager = NotificationManagerCompat.from(this)
        createNotificationChannel(CHANNEL_ID, CHANNEL_NAME)
        // Create notification default intent.
        val intent = Intent(applicationContext, HomeActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_PREVIOUS_IS_TOP
        contentPendingIntent = PendingIntent.getActivity(applicationContext, 0, intent, PENDING_INTENT_FLAGS)
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                startForeground(NOTIF_ID, buildNotification())
            } else {
                startForeground(NOTIF_ID, buildNotification(), FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            }
            isForegroundStarted = true
            return true
        } catch (e: Exception) {
            //ForegroundServiceStartNotAllowedException on API 31+, IllegalStateException below it.
            isForegroundStarted = false
            Timber.e(e, "WaveformDecodeService: startForeground() not allowed")
            return false
        }
    }

    /**
     * Builds a fresh [RemoteViews] reflecting the current decoding progress.
     *
     * RemoteViews accumulates every setter call in an internal action list that is serialized on
     * each notify(). Reusing a single instance across progress updates grows that list without
     * bound and eventually breaks the binder transaction limit (TransactionTooLargeException),
     * so a new instance is created for every notification instead.
     */
    private fun buildRemoteViews(): RemoteViews {
        val isNightMode = isUsingNightModeResources(applicationContext)

        val views = RemoteViews(packageName, R.layout.layout_progress_notification)
        views.setOnClickPendingIntent(R.id.btn_close, getCancelDecodePendingIntent(applicationContext))
        views.setTextViewText(R.id.txt_name, resources.getString(R.string.record_processing))
        views.setProgressBar(R.id.progress, 100, decodeProgress, false)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            views.setInt(
                R.id.container,
                "setBackgroundColor",
                this.resources.getColor(R.color.md_blue_700)
            )
            views.setInt(R.id.app_logo, "setVisibility", View.VISIBLE)
        } else {
            views.setInt(
                R.id.container,
                "setBackgroundColor",
                this.resources.getColor(R.color.transparent)
            )
            views.setInt(R.id.app_logo, "setVisibility", View.GONE)
            if (isNightMode) {
                views.setInt(R.id.txt_name, "setTextColor", this.resources.getColor(R.color.text_primary_light))
                views.setInt(R.id.txt_app_label, "setTextColor", this.resources.getColor(R.color.text_primary_light))
                views.setInt(R.id.btn_close, "setImageResource", R.drawable.ic_round_close)
            } else {
                views.setInt(R.id.txt_name, "setTextColor", this.resources.getColor(R.color.text_primary_dark))
                views.setInt(R.id.txt_app_label, "setTextColor", this.resources.getColor(R.color.text_primary_dark))
                views.setInt(R.id.btn_close, "setImageResource", R.drawable.ic_round_close_dark)
            }
        }
        return views
    }

    private fun buildNotification(): Notification {
        // Create notification builder.
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
        builder.setWhen(System.currentTimeMillis())
        builder.setContentTitle(resources.getString(R.string.app_name))
        builder.setSmallIcon(R.drawable.ic_loop)
        builder.priority = NotificationCompat.PRIORITY_DEFAULT
        // Make head-up notification.
        builder.setContentIntent(contentPendingIntent)
        builder.setCustomContentView(buildRemoteViews())
        builder.setCustomBigContentView(buildRemoteViews())
        builder.setOngoing(true)
        builder.setOnlyAlertOnce(true)
        builder.setDefaults(0)
        builder.setSound(null)
        return builder.build()
    }

    fun stopService() {
        // Each completion releases its read first. Keep the foreground service and owned
        // decoder queue alive until every accepted request finishes.
        if (!isCancel && libraryReads.isNotEmpty()) return
        if (Build.VERSION.SDK_INT>Build.VERSION_CODES.S_V2) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        isForegroundStarted = false
        stopSelf()
    }

    /**
     * Called by the system on API 35+ when a [android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC]
     * foreground service has been running for the maximum allowed duration (6 hours).
     * Stop the service gracefully so it doesn't get force-killed.
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        super.onTimeout(startId, fgsType)
        Timber.w("WaveformDecodeService: onTimeout — stopping foreground service after system-imposed limit")
        cancelGeneration++
        isCancel = true
        stopService()
    }

    @SuppressLint("WrongConstant")
    private fun getCancelDecodePendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, StopDecodeReceiver::class.java)
        intent.action = ACTION_CANCEL_DECODE
        return PendingIntent.getBroadcast(context, 15, intent, AppConstants.PENDING_INTENT_FLAGS)
    }

    private fun createNotificationChannel(channelId: String, channelName: String) {
        val channel = notificationManager.getNotificationChannel(channelId)
        if (channel == null) {
            val chan = NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_DEFAULT)
            chan.lightColor = Color.BLUE
            chan.lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
            chan.setSound(null, null)
            chan.enableLights(false)
            chan.enableVibration(false)
            notificationManager.createNotificationChannel(chan)
        } else {
            Timber.v("Channel already exists: %s", CHANNEL_ID)
        }
    }

    private fun updateNotification(percent: Int) {
        //Without a foreground start the progress notification would not be removed by
        //stopForeground() and would stay in the shade after decoding is done.
        if (!isForegroundStarted) return
        if (percent == notifiedProgress) return
        decodeProgress = percent
        notifiedProgress = percent
        com.dimowner.audiorecorder.v2.notifications.NotificationUpdates.post(this, NOTIF_ID, buildNotification())
    }

    fun setDecodeListener(listener: WaveformDecodeServiceListener?) {
        decodeListener = listener
    }

    fun hasPendingDecode(recordId: Long): Boolean = libraryReads.containsKey(recordId)

    class StopDecodeReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val stopIntent = Intent(context, WaveformDecodeService::class.java)
            stopIntent.action = intent.action
            try {
                //A plain start, the stop actions never promote the service to foreground.
                context.startService(stopIntent)
            } catch (e: Exception) {
                //The service is already gone and the app is in the background - nothing to stop.
                Timber.e(e, "Failed to deliver %s to WaveformDecodeService", intent.action)
            }
        }
    }

    private fun finishLibraryRead(recordId: Long) {
        libraryReads.remove(recordId)?.close()
        if (!serviceJob.isCancelled) com.dimowner.audiorecorder.v2.library.LibraryService.request(applicationContext)
    }

    inner class LocalBinder : Binder() {
        fun getService(): WaveformDecodeService = this@WaveformDecodeService
    }
}

interface WaveformDecodeServiceListener {
    fun onStartProcessing()
    fun onFinishProcessing(recordId: Long, decodedData: IntArray)
}
