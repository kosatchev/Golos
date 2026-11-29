package com.dimowner.audiorecorder.v2.library

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dimowner.audiorecorder.v2.audio.isOutOfSpace
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.HomeActivity
import com.dimowner.audiorecorder.v2.transcription.TranscriptionRepository
import com.dimowner.audiorecorder.v2.transcription.TranscriptionService
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

/** Copy temporary share grants while a visible foreground operation owns their lifetime. */
@AndroidEntryPoint
class AudioImportService : Service() {
    @Inject lateinit var library: LibraryRepository
    @Inject lateinit var transcription: TranscriptionRepository
    @Inject lateinit var importer: AudioImporter
    @Inject lateinit var status: AudioImportStatus
    @Inject lateinit var prefs: com.dimowner.audiorecorder.v2.data.PrefsV2
    @Inject lateinit var records: com.dimowner.audiorecorder.v2.data.RecordsDataSource
    @Inject lateinit var player: com.dimowner.audiorecorder.v2.audio.PlaybackController
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private var pending = 0
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.import_title), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, HomeActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_audiotrack_64)
            .setContentTitle(getString(R.string.import_running)).setContentIntent(open)
            .setOngoing(true).setProgress(0, 0, true).build()
        try { startForeground(1013, notification) } catch (error: RuntimeException) {
            timber.log.Timber.w(error); stopSelfResult(startId); return START_NOT_STICKY
        }
        @Suppress("DEPRECATION")
        val uris = intent?.getParcelableArrayListExtra<Uri>(STREAMS).orEmpty()
        val destination = library.snapshot.value
        val openAfter = intent?.getBooleanExtra(OPEN_AFTER, false) == true
        pending++
        status.begin()
        scope.launch {
            try {
                mutex.withLock {
                    for (uri in uris) {
                        var imported = false
                        try {
                            withContext(Dispatchers.IO) {
                                val id = importer.import(uri, destination, openAfter)
                                imported = true
                                if (openAfter) {
                                    player.stop()
                                    prefs.activeRecordId = id
                                    records.getRecord(id)?.let { record ->
                                        if (!isDocumentPath(record.path)) com.dimowner.audiorecorder.v2.audio.WaveformDecodeService.request(
                                            this@AudioImportService, id, record.path, record.durationMills)
                                    }
                                    status.opened(id)
                                } else transcription.enqueue(id)
                            }
                            if (!openAfter) {
                                if (!TranscriptionService.request(this@AudioImportService)) {
                                    withContext(Dispatchers.IO) { transcription.startFailed() }
                                    throw IllegalStateException("Transcription foreground start refused")
                                }
                                transcription.watchServiceStart()
                            }
                            Toast.makeText(this@AudioImportService, R.string.import_done, Toast.LENGTH_LONG).show()
                        } catch (cancel: CancellationException) { throw cancel
                        } catch (error: Exception) {
                            timber.log.Timber.w(error, "Audio import failed")
                            Toast.makeText(this@AudioImportService, when {
                                imported -> R.string.transcription_start_failed
                                error is com.dimowner.audiorecorder.v2.audio.NotEnoughSpaceException || error.isOutOfSpace() -> R.string.msg_not_enough_storage_space
                                error is SecurityException -> R.string.error_permission_denied
                                else -> R.string.import_failed
                            }, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            } finally {
                pending--
                status.finish()
                if (pending == 0) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    override fun onTimeout(startId: Int, fgsType: Int) { scope.cancel(); stopSelf() }

    companion object {
        private const val CHANNEL = "audio_import"
        private const val STREAMS = "import_streams"
        private const val OPEN_AFTER = "open_after_import"
        fun request(context: Context, uris: ArrayList<Uri>, openAfter: Boolean = false) {
            require(uris.isNotEmpty())
            val intent = Intent(context, AudioImportService::class.java).putParcelableArrayListExtra(STREAMS, uris).putExtra(OPEN_AFTER, openAfter)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData = android.content.ClipData.newRawUri("audio", uris.first()).apply {
                uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) }
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
