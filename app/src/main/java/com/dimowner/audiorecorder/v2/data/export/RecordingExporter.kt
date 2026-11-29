package com.dimowner.audiorecorder.v2.data.export

import android.content.Context
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.util.OnCopyListListener
import com.dimowner.audiorecorder.v2.data.extensions.formatTransferResult
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Sources are resolved by ID under the library lock; only immutable snapshots are exported. */
class RecordingExporter @Inject constructor(@ApplicationContext private val context: Context,
    private val library: LibraryRepository, private val downloads: RecordingDownloads) {
    suspend fun export(ids: List<Long>, listener: OnCopyListListener): ExportReport {
        val directory = File(context.cacheDir, "recording-exports/${UUID.randomUUID()}")
        var preparationFailures = 0
        val prepared = mutableListOf<ExportSnapshot>()
        val coroutine = currentCoroutineContext()
        fun checkCancelled() {
            coroutine.ensureActive()
            if (listener.isCancel) throw CancellationException()
        }
        try {
            check(directory.mkdirs())
            for (id in ids.distinct()) {
                checkCancelled()
                try {
                    prepared += library.prepareExport(id, File(directory, id.toString()), ::checkCancelled)
                } catch (cancel: CancellationException) { throw cancel
                } catch (failure: Exception) {
                    timber.log.Timber.w(failure, "Cannot prepare recording %s for export", id)
                    preparationFailures++
                }
            }
            val copy = if (prepared.isEmpty()) ExportReport(0, 0, false) else downloads.download(
                prepared.map { it.audio }, prepared.mapNotNull { it.text?.let { text -> it.audio to text } }.toMap(),
                object : OnCopyListListener {
                    override fun isCancel() = listener.isCancel
                    override fun onStartCopy(name: String) = listener.onStartCopy(name)
                    override fun onCopyProgress(percent: Int) = listener.onCopyProgress(percent)
                    override fun onCanceled() {}
                    override fun onCopyFinish(message: String) {}
                    override fun onError(message: String) {}
                })
            val result = copy.copy(failed = copy.failed + preparationFailures)
            when {
                result.cancelled -> listener.onCanceled()
                result.failed > 0 -> listener.onError(context.formatTransferResult(result.copied, result.failed))
                else -> listener.onCopyFinish(context.resources.getQuantityString(R.plurals.downloading_success_count,
                    result.copied, result.copied))
            }
            return result
        } catch (cancel: CancellationException) {
            listener.onCanceled()
            throw cancel
        } finally { directory.deleteRecursively() }
    }
}

data class ExportSnapshot(val audio: File, val text: File?)
data class ExportReport(val copied: Int, val failed: Int, val cancelled: Boolean)
