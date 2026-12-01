package com.dimowner.audiorecorder.v2.editing

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.HomeActivity
import com.dimowner.audiorecorder.v2.audio.startMediaProcessingForeground
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import com.dimowner.audiorecorder.v2.library.LibraryService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import javax.inject.Singleton

enum class AudioEditPhase { PREPARING, CANCELLING, FINISHING }
data class AudioEditState(val busy: Boolean = false, val revision: Long = 0, val error: String = "",
    val completedIds: List<Long> = emptyList(), val phase: AudioEditPhase = AudioEditPhase.PREPARING)
@Singleton class AudioEditStatus @Inject constructor() {
    val state = MutableStateFlow(AudioEditState())
    private var cancellation = EditCancellation()
    @Synchronized fun begin(): EditCancellation? {
        if (state.value.busy) return null
        cancellation = EditCancellation()
        state.update { it.copy(busy = true, error = "", phase = AudioEditPhase.PREPARING) }
        return cancellation
    }
    @Synchronized fun operation(): EditCancellation = if (state.value.busy) cancellation else requireNotNull(begin())
    @Synchronized fun cancel() {
        if (state.value.busy && cancellation.cancel()) state.update { it.copy(phase = AudioEditPhase.CANCELLING) }
    }
    fun finishing() { state.update { it.copy(phase = AudioEditPhase.FINISHING) } }
}

@AndroidEntryPoint
class AudioEditService : Service() {
    @Inject lateinit var library: LibraryRepository
    @Inject lateinit var transcription: com.dimowner.audiorecorder.v2.transcription.TranscriptionRepository
    @Inject lateinit var status: AudioEditStatus
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private var wake: PowerManager.WakeLock? = null
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) { status.cancel(); if (worker == null) stopSelf(startId); return START_NOT_STICKY }
        if (worker != null) return START_NOT_STICKY
        val action = intent?.getStringExtra("edit")?.let { runCatching { AudioEditAction.valueOf(it) }.getOrNull() }
        @Suppress("DEPRECATION")
        val source = runCatching { intent?.getParcelableExtra<AudioEditSource>(SOURCE) }.getOrNull()
        if (source == null || action == null) {
            status.state.update { it.copy(busy = false, error = getString(R.string.edit_failed)) }
            stopSelf(startId); return START_NOT_STICKY
        }
        val id = source.recordId
        val operation = status.operation()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.edit_title), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 10, Intent(this, HomeActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val cancel = PendingIntent.getService(this, 11, Intent(this, AudioEditService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE)
        fun notification(): Notification {
            val phase = status.state.value.phase
            val label = when (phase) {
                AudioEditPhase.PREPARING -> R.string.edit_working
                AudioEditPhase.CANCELLING -> R.string.edit_cancelling
                AudioEditPhase.FINISHING -> R.string.edit_finishing
            }
            return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_audiotrack_64)
                .setContentTitle(getString(label)).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setProgress(0, 0, true)
                .apply { if (phase == AudioEditPhase.PREPARING) addAction(0, getString(R.string.transcription_cancel), cancel) }.build()
        }
        try {
            startMediaProcessingForeground(this, 1011, notification())
        } catch (failure: RuntimeException) {
            status.state.update { it.copy(busy = false, error = getString(R.string.edit_failed)) }; stopSelf(startId); return START_NOT_STICKY
        }
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AudioRecorder:audio-edit")
            .apply { setReferenceCounted(false); acquire(30 * 60_000L) }
        worker = scope.launch {
            val notifications = launch { status.state.collect {
                if (it.busy) try { manager.notify(1011, notification()) } catch (_: SecurityException) { }
            } }
            try {
                // Cancellation is checked by the operation token. Once committed, publish its
                // outcome inside this context even if the service's parent job was cancelled.
                withContext(NonCancellable + Dispatchers.IO) {
                    val ids = library.editRecord(id, intent.getLongExtra("at", 0), action, operation, status::finishing,
                        end = if (intent.hasExtra("end")) intent.getLongExtra("end", 0) else null,
                        splitNames = intent.getStringArrayListExtra("splitNames"), sourceStart = intent.getLongExtra("sourceStart", 0), segments = intent.getStringExtra("segments"),
                        output = intent.getStringExtra("output")?.let { AudioEditOutput.valueOf(it) } ?: AudioEditOutput.AUTO,
                        expectedSource = source)
                    status.state.update { it.copy(revision = it.revision + 1, completedIds = ids) }
                    LibraryService.request(this@AudioEditService)
                    if (intent.getBooleanExtra("transcribe", false)) {
                        try {
                            ids.forEach { transcription.enqueue(it, force = true) }
                            if (!com.dimowner.audiorecorder.v2.transcription.TranscriptionService.request(this@AudioEditService)) transcription.startFailed()
                            else transcription.watchServiceStart()
                        } catch (error: Exception) {
                            timber.log.Timber.w(error, "Saved audio could not be queued")
                            status.state.update { it.copy(error = getString(R.string.transcription_start_failed)) }
                        }
                    }
                }
            } catch (_: CancellationException) {
            } catch (failure: Exception) {
                timber.log.Timber.w(failure, "Audio edit failed; original retained")
                status.state.update { it.copy(error = when {
                    failure is AudioSplitNameConflict -> getString(R.string.editor_split_name_conflict, failure.fileName)
                    failure is com.dimowner.audiorecorder.v2.data.RecordOperationRejected &&
                        failure.reason == com.dimowner.audiorecorder.v2.data.RecordFailure.SOURCE_CHANGED -> getString(R.string.operation_source_changed)
                    else -> getString(R.string.edit_failed)
                }) }
            } finally {
                notifications.cancel()
                wake?.let { if (it.isHeld) it.release() }; wake = null
                status.state.update { it.copy(busy = false) }
                worker = null; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
            }
        }
        return START_NOT_STICKY
    }
    override fun onTimeout(startId: Int, fgsType: Int) { status.cancel(); scope.cancel(); stopSelf() }
    override fun onDestroy() { status.cancel(); scope.cancel(); wake?.let { if (it.isHeld) it.release() }; super.onDestroy() }
    companion object {
        private const val CHANNEL = "audio_editing"
        private const val CANCEL = "cancel_audio_edit"
        internal const val SOURCE = "edit_source"
        fun request(context: Context, source: AudioEditSource, at: Long, action: AudioEditAction, end: Long? = null, splitNames: List<String>? = null, sourceStart: Long = 0, segments: String? = null, transcribe: Boolean = false, output: AudioEditOutput = AudioEditOutput.AUTO) =
            ContextCompat.startForegroundService(context, Intent(context, AudioEditService::class.java)
                .putExtra(SOURCE, source).putExtra("output", output.name).putExtra("transcribe", transcribe).putExtra("segments", segments).putExtra("sourceStart", sourceStart).putExtra("at", at).putExtra("edit", action.name)
                .apply { if (end != null) putExtra("end", end)
                    if (splitNames != null) putStringArrayListExtra("splitNames", ArrayList(splitNames)) })
    }
}
