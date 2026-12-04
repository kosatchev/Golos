package com.dimowner.audiorecorder.v2.audio

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.dimowner.audiorecorder.AppConstants
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.util.OnCopyListListener
import com.dimowner.audiorecorder.v2.app.HomeActivity
import com.dimowner.audiorecorder.v2.app.ExportPermissionActivity
import com.dimowner.audiorecorder.v2.data.export.RecordingExporter
import com.dimowner.audiorecorder.v2.notifications.NotificationUpdates
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** Serial foreground export queue; the UI only submits stable IDs. */
@AndroidEntryPoint
class AudioExportService : Service() {
    @Inject lateinit var fragments: com.dimowner.audiorecorder.v2.data.export.FragmentSharing
    @Inject lateinit var exporter: RecordingExporter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requests = Channel<Request>(Channel.UNLIMITED)
    private var pending = 0
    private var lastProgress = -1
    private var lastText = ""
    @Volatile private var cancelled = false
    private data class Request(val ids: List<Long>, val startId: Int, val fragment: com.dimowner.audiorecorder.v2.data.export.FragmentShareRequest? = null)
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        NotificationManagerCompat.from(this).createNotificationChannel(NotificationChannel(CHANNEL,
            getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW))
        scope.launch {
            for (request in requests) try {
                if (request.fragment != null) fragments.prepare(request.fragment) else exporter.export(request.ids, object : OnCopyListListener {
                    override fun isCancel() = cancelled
                    override fun onStartCopy(name: String) = update(name, 0)
                    override fun onCopyProgress(percent: Int) = update(getString(R.string.downloading, ""), percent)
                    override fun onCanceled() = message(getString(R.string.downloading_cancel))
                    override fun onCopyFinish(message: String) = message(message)
                    override fun onError(message: String) = message(message)
                })
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) {
                timber.log.Timber.w(failure, "Export failed")
                message(getString(R.string.library_error))
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    pending--
                    if (pending == 0) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelfResult(request.startId) }
                }
            }
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) { cancelled = true; requests.close(); scope.cancel(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        val fragment = intent?.getParcelableExtra<com.dimowner.audiorecorder.v2.data.export.FragmentShareRequest>(FRAGMENT)
        val ids = intent?.getLongArrayExtra(IDS)?.toList()?.distinct().orEmpty()
        if (ids.isEmpty() && fragment == null) { stopSelfResult(startId); return START_NOT_STICKY }
        if (fragment == null && ExportPermissionActivity.requiresPermission(this)) {
            message(getString(R.string.error_permission_denied)); stopSelfResult(startId); return START_NOT_STICKY
        }
        try {
            val notification = notification(getString(R.string.downloading, ""), 0)
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTIFICATION, notification)
            pending++
            check(requests.trySend(Request(ids, startId, fragment)).isSuccess)
        } catch (failure: Exception) {
            fragment?.let { fragments.failed(it.token) }
            timber.log.Timber.w(failure, "Export foreground start failed")
            message(getString(R.string.library_error)); stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() { if (fragments.state.value.busy) fragments.cancelPending(); cancelled = true; requests.close(); scope.cancel(); super.onDestroy() }
    override fun onTimeout(startId: Int, fgsType: Int) { cancelled = true; scope.cancel(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    private fun message(text: String) { android.os.Handler(mainLooper).post { Toast.makeText(this, text, Toast.LENGTH_LONG).show() } }
    private fun update(text: String, progress: Int) {
        if (text == lastText && progress == lastProgress) return
        lastText = text; lastProgress = progress
        NotificationUpdates.post(this, NOTIFICATION, notification(text, progress))
    }
    private fun notification(text: String, progress: Int): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, HomeActivity::class.java), AppConstants.PENDING_INTENT_FLAGS)
        val cancel = PendingIntent.getService(this, NOTIFICATION, Intent(this, AudioExportService::class.java).setAction(CANCEL), AppConstants.PENDING_INTENT_FLAGS)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_save_alt).setContentTitle(getString(R.string.app_name))
            .setContentText(text).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(100, progress, progress == 0).addAction(0, getString(R.string.btn_cancel), cancel).build()
    }
    companion object {
        private const val CHANNEL = "com.dimowner.audiorecorder.Download.Notification"
        private const val NOTIFICATION = 105
        internal const val IDS = "record_ids"
        private const val FRAGMENT = "fragment_request"
        fun requestFragment(context: Context, request: com.dimowner.audiorecorder.v2.data.export.FragmentShareRequest) {
            ContextCompat.startForegroundService(context, Intent(context, AudioExportService::class.java).putExtra(FRAGMENT, request))
        }
        private const val CANCEL = "cancel_export"
        fun request(context: Context, id: Long) = request(context, arrayListOf(id))
        fun request(context: Context, ids: ArrayList<Long>) {
            if (ids.isEmpty()) return
            if (ExportPermissionActivity.requiresPermission(context)) {
                context.startActivity(Intent(context, ExportPermissionActivity::class.java)
                    .putExtra(IDS, ids.distinct().toLongArray()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            ContextCompat.startForegroundService(context, Intent(context, AudioExportService::class.java).putExtra(IDS, ids.toLongArray()))
        }
    }
}
