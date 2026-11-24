package com.dimowner.audiorecorder.v2.library

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.HomeActivity
import com.dimowner.audiorecorder.v2.transcription.TranscriptionRepository
import com.dimowner.audiorecorder.v2.transcription.TranscriptionService
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import javax.inject.Inject

/** Copy temporary share grants while a visible foreground operation owns their lifetime. */
@AndroidEntryPoint
class AudioImportService : Service() {
    @Inject lateinit var library: LibraryRepository
    @Inject lateinit var transcription: TranscriptionRepository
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
        pending++
        scope.launch {
            try {
                mutex.withLock {
                    for (uri in uris) {
                        var imported = false
                        try {
                            withContext(Dispatchers.IO) {
                                val id = importOne(uri, destination)
                                imported = true
                                transcription.enqueue(id)
                            }
                            if (!TranscriptionService.request(this@AudioImportService)) {
                                withContext(Dispatchers.IO) { transcription.startFailed() }
                                throw IllegalStateException("Transcription foreground start refused")
                            }
                            transcription.watchServiceStart()
                            Toast.makeText(this@AudioImportService, R.string.import_done, Toast.LENGTH_LONG).show()
                        } catch (cancel: CancellationException) { throw cancel
                        } catch (error: Exception) {
                            timber.log.Timber.w(error, "Audio import failed")
                            Toast.makeText(this@AudioImportService, if (imported) R.string.transcription_start_failed else R.string.import_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            } finally {
                pending--
                if (pending == 0) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun importOne(uri: Uri, destination: LibrarySnapshot): Long {
        require(uri.scheme == "content")
        val displayName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: throw java.io.IOException("Missing audio name")
        require(SafStorage.supported(displayName)) { "Unsupported audio format" }
        val directory = File(filesDir, LibraryRepository.IMPORT_DIRECTORY)
        check(directory.isDirectory || directory.mkdirs())
        val name = File(displayName.replace('\\', '/')).name
        val file = File(directory, "${name.substringBeforeLast('.').take(100)} (${UUID.randomUUID()}).${name.substringAfterLast('.').lowercase(java.util.Locale.ROOT)}")
        var registered = false
        try {
            contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            } }
            val metadata = SafStorage(this).metadata(LibraryDocument(file.absolutePath, file.name, "", file.length(), file.lastModified()))
            return library.importAudio(file, metadata, destination) { registered = true }
        } finally { if (!registered) file.delete() }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    override fun onTimeout(startId: Int, fgsType: Int) { scope.cancel(); stopSelf() }

    companion object {
        private const val CHANNEL = "audio_import"
        private const val STREAMS = "import_streams"
        fun request(context: Context, uris: ArrayList<Uri>) {
            val intent = Intent(context, AudioImportService::class.java).putParcelableArrayListExtra(STREAMS, uris)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData = android.content.ClipData.newRawUri("audio", uris.first()).apply {
                uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) }
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
