/*
 * Copyright 2026 Dmytro Ponomarenko
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.dimowner.audiorecorder.audio.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import com.dimowner.audiorecorder.v2.app.AppLaunchViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.dimowner.audiorecorder.AppConstants
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.exception.AppException
import com.dimowner.audiorecorder.util.TimeUtils
import com.dimowner.audiorecorder.v2.app.HomeActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import timber.log.Timber
import javax.inject.Inject

@AndroidEntryPoint
class AudioPlaybackService : Service() {

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "audio_playback_channel"
        private const val NOTIFICATION_UPDATE_INTERVAL = 5000L // 5 seconds

        private const val ACTION_START_PLAYBACK = "com.dimowner.audiorecorder.ACTION_START_PLAYBACK"
        private const val ACTION_PAUSE_RESUME_PLAYBACK = "com.dimowner.audiorecorder.ACTION_PAUSE_RESUME_PLAYBACK"
        private const val ACTION_STOP_PLAYBACK = "com.dimowner.audiorecorder.ACTION_STOP_PLAYBACK"

        const val EXTRA_FILE_PATH = "extra_file_path"
        const val EXTRA_FILE_NAME = "extra_file_name"
        const val EXTRA_DURATION = "extra_duration"
        private const val ACTION_QUEUE_STEP = "com.dimowner.audiorecorder.QUEUE_STEP"
        private const val EXTRA_DIRECTION = "queue_direction"
        fun stepQueue(context: Context, direction: Int) {
            context.startService(Intent(context, AudioPlaybackService::class.java)
                .setAction(ACTION_QUEUE_STEP).putExtra(EXTRA_DIRECTION, direction))
        }
        private const val EXTRA_POSITION = "start_position"
        private const val EXTRA_START_REQUEST = "start_request"

        fun startServiceForeground(context: Context, name: String, path: String, durationMills: Long, request: String, positionMs: Long? = null) {
            val intent = Intent(context, AudioPlaybackService::class.java)
            intent.setAction(ACTION_START_PLAYBACK)
            intent.putExtra(EXTRA_FILE_PATH, path)
            intent.putExtra(EXTRA_FILE_NAME, name)
            intent.putExtra(EXTRA_DURATION, durationMills)
            intent.putExtra(EXTRA_START_REQUEST, request)
            if (positionMs != null) intent.putExtra(EXTRA_POSITION, positionMs)
            context.startForegroundService(intent)
        }
    }

    private val binder = ServiceBinder()

    @Inject
    lateinit var audioPlayer: com.dimowner.audiorecorder.v2.audio.PlaybackController

    @Inject lateinit var prefs: com.dimowner.audiorecorder.v2.data.PrefsV2
    @Inject lateinit var library: com.dimowner.audiorecorder.v2.library.LibraryRepository
    internal var queueDispatcher: CoroutineDispatcher = Dispatchers.IO
    private val queueScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var queueJob: Job? = null
    private val notificationHandler = Handler(Looper.getMainLooper())
    private var notificationManager: NotificationManager? = null
    private var mediaSession: MediaSessionCompat? = null

    private val _playbackState = MutableStateFlow(PlaybackState())

    private var currentFilePath: String? = null
    private var currentFileName: String? = null
    private var currentDuration: Long = 0L
    private var playerCallback: PlayerContractNew.PlayerCallback? = null

    inner class ServiceBinder : Binder() {
        fun getService(): AudioPlaybackService = this@AudioPlaybackService
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        setupPlayerCallbacks()
        setupMediaSession()
        queueScope.launch {
            combine(audioPlayer.queue, audioPlayer.snapshot.map { Triple(it.speed, it.path, it.name) }.distinctUntilChanged()) { queue, _ -> queue }
                .collect { queue ->
                    if (queue.items.isEmpty()) queueJob?.cancel()
                    val source = audioPlayer.snapshot.value
                    if (currentFilePath != null && source.name != null) {
                        currentFilePath = source.path
                        currentFileName = source.name
                        _playbackState.value = _playbackState.value.copy(trackName = source.name)
                    }
                    if (currentFilePath != null) updateNotification()
                }
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_QUEUE_STEP -> {
                stepQueue(intent.getIntExtra(EXTRA_DIRECTION, 1))
            }
            ACTION_START_PLAYBACK -> handleStartServiceAction(intent, startId)
            ACTION_PAUSE_RESUME_PLAYBACK -> handlePlayPauseAction()
            ACTION_STOP_PLAYBACK -> handleStopAction()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Timber.d("AudioPlaybackService onTaskRemoved: stopping playback")
        // Preparing playback reports neither playing nor paused. It still belongs to this
        // service and must not start later after its foreground notification is removed.
        queueJob?.cancel()
        audioPlayer.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        queueScope.cancel()
        stopNotificationUpdates()
        playerCallback?.let(audioPlayer::removePlayerCallback)
        playerCallback = null
        audioPlayer.stop()
        mediaSession?.release()
        mediaSession = null
        notificationManager = null
    }

    private fun setupMediaSession() {
        mediaSession = MediaSessionCompat(this, "GolosPlayback").apply { setCallback(mediaCallbacks()) }
    }

    internal fun mediaCallbacks(): MediaSessionCompat.Callback = object : MediaSessionCompat.Callback() {
        override fun onPlay() { if (queueJob?.isActive != true) resume() }
        override fun onPause() { pause() }
        override fun onStop() { stop() }
        override fun onSeekTo(pos: Long) { seek(pos) }
        override fun onSkipToNext() { stepQueue(1) }
        override fun onSkipToPrevious() { stepQueue(-1) }
    }

    private fun publishSessionState() {
        val state = _playbackState.value
        val queued = audioPlayer.queue.value.items.isNotEmpty()
        val actions = PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_STOP or PlaybackStateCompat.ACTION_SEEK_TO or
            (if (queued) PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS else 0L)
        val status = when {
            state.isPlaying -> PlaybackStateCompat.STATE_PLAYING
            state.isPaused -> PlaybackStateCompat.STATE_PAUSED
            currentFilePath != null -> PlaybackStateCompat.STATE_BUFFERING
            else -> PlaybackStateCompat.STATE_STOPPED
        }
        mediaSession?.setPlaybackState(PlaybackStateCompat.Builder().setActions(actions)
            .setState(status, state.currentPositionMills, if (state.isPlaying) audioPlayer.getPlaybackSpeed() else 0f).build())
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_playback_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_playback_description)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            setSound(null, null)
            enableLights(false)
            enableVibration(false)
        }

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(channel)

    }

    private fun setupPlayerCallbacks() {
        if (playerCallback != null) return
        val callback = object : PlayerContractNew.PlayerCallback {
            override fun onCompletePlay(): Boolean {
                return stepQueue(1)
            }
            override fun onStartPlay() {
                _playbackState.value = _playbackState.value.copy(
                    isPlaying = true,
                    isPaused = false
                )
                startNotificationUpdates()
                updateNotification()
            }

            override fun onPlayProgress(mills: Long) {
                _playbackState.value = _playbackState.value.copy(
                    currentPositionMills = mills
                )
            }

            override fun onPausePlay() {
                _playbackState.value = _playbackState.value.copy(
                    isPlaying = false,
                    isPaused = true
                )
                updateNotification()
            }

            override fun onSeek(mills: Long) {
                _playbackState.value = _playbackState.value.copy(
                    currentPositionMills = mills
                )
                publishSessionState()
            }

            override fun onStopPlay() {
                queueJob?.cancel()
                currentFilePath = null
                _playbackState.value = _playbackState.value.copy(
                    isPlaying = false,
                    isPaused = false,
                    currentPositionMills = 0L,
                    trackName = null,
                    duration = 0L
                )
                mediaSession?.isActive = false
                stopNotificationUpdates()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }

            override fun onError(throwable: AppException) {
                queueJob?.cancel()
                currentFilePath = null
                Timber.e(throwable)
                _playbackState.value = _playbackState.value.copy(
                    isPlaying = false,
                    isPaused = false,
                    error = throwable
                )
                mediaSession?.isActive = false
                stopNotificationUpdates()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        playerCallback = callback
        audioPlayer.addPlayerCallback(callback)
    }

    private fun stepQueue(direction: Int): Boolean {
        if (direction != -1 && direction != 1) return false
        val request = audioPlayer.prepareQueueStep(direction) ?: return false
        queueJob?.cancel()
        queueJob = queueScope.launch {
            var current = request
            try {
                startForegroundWithNotification()
                while (true) {
                    val item = withContext(queueDispatcher) { library.playbackQueueItem(current.item.id) }
                    ensureActive()
                    if (item != null) {
                        audioPlayer.startQueueItem(current, item) {
                            prefs.activeRecordId = item.id
                            audioPlayer.setPlaybackInterval(com.dimowner.audiorecorder.v2.audio.PlaybackInterval(item.path, item.duration))
                            play(item.path, item.name, item.duration)
                            audioPlayer.seek(0L)
                        }
                        return@launch
                    }
                    val next = audioPlayer.skipQueueItem(current)
                    if (next == null) { audioPlayer.finishQueue(current); return@launch }
                    current = next
                }
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) {
                Timber.w(failure, "Could not resolve playback queue item")
                audioPlayer.finishQueue(current)
            }
        }
        return true
    }

    fun play(filePath: String, fileName: String, duration: Long) {
        currentFilePath = filePath
        currentFileName = fileName
        currentDuration = duration

        _playbackState.value = _playbackState.value.copy(
            trackName = fileName,
            currentPositionMills = 0L,
            isPlaying = false, isPaused = false,
            duration = duration,
            error = null
        )

        // Android 15+ permits background audio focus only after foreground promotion.
        startForegroundWithNotification()
        audioPlayer.play(filePath)
    }

    fun pause() {
        queueJob?.cancel()
        audioPlayer.pause()
    }

    fun resume() {
        queueJob?.cancel()
        if (audioPlayer.isPaused()) {
            audioPlayer.unpause()
        }
    }

    fun stop() {
        queueJob?.cancel()
        audioPlayer.stop()
    }

    fun seek(mills: Long) {
        audioPlayer.seek(mills)
    }

    fun isPlaying(): Boolean = audioPlayer.isPlaying()

    fun getCurrentProgress(): Long {
        return _playbackState.value.currentPositionMills
    }

    fun isPaused(): Boolean = audioPlayer.isPaused()

    private fun handleStartServiceAction(intent: Intent, startId: Int) {
        val filePath = intent.getStringExtra(EXTRA_FILE_PATH)
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: getString(R.string.app_name)
        val duration = intent.getLongExtra(EXTRA_DURATION, 0L)

        val accepted = filePath != null && audioPlayer.startIfCurrent(intent.getStringExtra(EXTRA_START_REQUEST)) {
            queueJob?.cancel()
            play(filePath, fileName, duration)
            if (intent.hasExtra(EXTRA_POSITION)) audioPlayer.seek(intent.getLongExtra(EXTRA_POSITION, 0L))
        }
        if (!accepted && currentFilePath == null && queueJob?.isActive != true) {
            // A rejected startForegroundService command still owes Android a promotion.
            startForegroundWithNotification()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
        }
    }

    private fun handlePlayPauseAction() {
        if (queueJob?.isActive == true) { pause(); return }
        if (audioPlayer.isPlaying()) {
            pause()
        } else if (audioPlayer.isPaused()) {
            resume()
        }
    }

    private fun handleStopAction() {
        stop()
    }

    private fun startNotificationUpdates() {
        stopNotificationUpdates()
        notificationHandler.postDelayed(object : Runnable {
            override fun run() {
                if (audioPlayer.isPlaying()) {
                    updateNotification()
                    notificationHandler.postDelayed(this, NOTIFICATION_UPDATE_INTERVAL)
                }
            }
        }, NOTIFICATION_UPDATE_INTERVAL)
    }

    private fun stopNotificationUpdates() {
        notificationHandler.removeCallbacksAndMessages(null)
    }

    private fun startForegroundWithNotification() {
        val state = _playbackState.value
        val notification = buildNotification(
            trackName = state.trackName ?: getString(R.string.app_name),
            currentPosition = state.currentPositionMills,
            duration = state.duration,
            isPlaying = state.isPlaying,
            isPaused = state.isPaused
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification() {
        val state = _playbackState.value
        val notification = buildNotification(
            trackName = state.trackName ?: getString(R.string.app_name),
            currentPosition = state.currentPositionMills,
            duration = state.duration,
            isPlaying = state.isPlaying,
            isPaused = state.isPaused
        )

        notificationManager?.notify(NOTIFICATION_ID, notification)
    }

    private fun buildNotification(
        trackName: String,
        currentPosition: Long,
        duration: Long,
        isPlaying: Boolean,
        isPaused: Boolean
    ): Notification {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, HomeActivity::class.java).apply {
                action = if (audioPlayer.queue.value.items.isNotEmpty()) AppLaunchViewModel.SHOW_QUEUE else AppLaunchViewModel.SHOW_PLAYER
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            flags
        )

        val playPauseIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, AudioPlaybackService::class.java).apply {
                action = ACTION_PAUSE_RESUME_PLAYBACK
            },
            flags
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AudioPlaybackService::class.java).apply {
                action = ACTION_STOP_PLAYBACK
            },
            AppConstants.PENDING_INTENT_FLAGS or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val playPauseIcon: Int
        val playPauseText: String

        when {
            isPlaying -> {
                playPauseIcon = R.drawable.ic_pause_light
                playPauseText = getString(R.string.button_pause)
            }
            isPaused -> {
                playPauseIcon = R.drawable.ic_play_light
                playPauseText = getString(R.string.button_resume)
            }
            else -> {
                playPauseIcon = R.drawable.ic_play_light
                playPauseText = getString(R.string.btn_play)
            }
        }

        val timeText = if (duration > 0) {
            "${TimeUtils.formatTimeIntervalHourMinSec2(currentPosition)} / ${TimeUtils.formatTimeIntervalHourMinSec2(duration)}"
        } else {
            TimeUtils.formatTimeIntervalHourMinSec2(currentPosition)
        }

        val queue = audioPlayer.queue.value
        val queued = queue.items.isNotEmpty()
        val title = if (queued) "${queue.counter} · $trackName" else trackName
        mediaSession?.apply {
            isActive = true
            setSessionActivity(contentIntent)
            setMetadata(MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration)
                .apply {
                    if (queued) {
                        putLong(MediaMetadataCompat.METADATA_KEY_TRACK_NUMBER, queue.index + 1L)
                        putLong(MediaMetadataCompat.METADATA_KEY_NUM_TRACKS, queue.items.size.toLong())
                    }
                }.build())
        }
        publishSessionState()
        fun queueIntent(direction: Int, requestCode: Int) = PendingIntent.getService(this, requestCode,
            Intent(this, AudioPlaybackService::class.java).setAction(ACTION_QUEUE_STEP).putExtra(EXTRA_DIRECTION, direction), flags)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(timeText)
            .setSmallIcon(R.drawable.ic_play_circle)
            .setContentIntent(contentIntent)
            .setShowWhen(false)
        if (queued) builder.addAction(R.drawable.ic_skip_previous, getString(R.string.btn_previous), queueIntent(-1, 2))
        builder.addAction(playPauseIcon, playPauseText, playPauseIntent)
        if (queued) builder.addAction(R.drawable.ic_skip_next, getString(R.string.btn_next), queueIntent(1, 3))
        builder.addAction(R.drawable.ic_stop, getString(R.string.button_stop), stopIntent)
        val style = androidx.media.app.NotificationCompat.MediaStyle()
        mediaSession?.let { style.setMediaSession(it.sessionToken) }
        style.setShowActionsInCompactView(*(if (queued) intArrayOf(0, 1, 2) else intArrayOf(0, 1)))
        return builder.setStyle(style)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setDefaults(0)
            .setSound(null)
            .build()
    }
}

internal data class PlaybackState(
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val currentPositionMills: Long = 0L,
    val trackName: String? = null,
    val duration: Long = 0L,
    val error: AppException? = null
)
