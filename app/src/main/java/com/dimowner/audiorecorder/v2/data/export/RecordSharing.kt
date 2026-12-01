package com.dimowner.audiorecorder.v2.data.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.*
import com.dimowner.audiorecorder.v2.library.AudioLocation
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import javax.inject.Inject

/** Shared chooser policy for Home and batch/single library actions. */
class RecordSharing @Inject constructor(@ApplicationContext private val context: Context,
    private val library: LibraryRepository) {
    private fun uri(source: ShareSource): Uri = when (val location = AudioLocation.parse(source.path)) {
        is AudioLocation.Document -> location.uri
        is AudioLocation.LocalFile -> FileProvider.getUriForFile(context, "${context.packageName}.app_file_provider", location.file)
    }
    private suspend fun perform(action: suspend () -> Unit): RecordResult<Unit> = try {
        action(); RecordResult.Success(Unit)
    } catch (cancel: CancellationException) { throw cancel
    } catch (rejected: RecordOperationRejected) { RecordResult.Failure(rejected.reason, rejected)
    } catch (denied: SecurityException) { RecordResult.Failure(RecordFailure.PERMISSION, denied)
    } catch (failure: Exception) { RecordResult.Failure(RecordFailure.IO, failure) }
    suspend fun share(ids: List<Long>): RecordResult<Unit> = perform {
        val sources = withContext(Dispatchers.IO) { library.shareSources(ids) }
        val uris = sources.map(::uri)
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).setType(audioMime(sources.single().format))
            .putExtra(Intent.EXTRA_STREAM, uris.single()) else Intent(Intent.ACTION_SEND_MULTIPLE).setType("audio/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(sources.first().name, uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        val title = if (uris.size == 1) context.getString(R.string.share_record, sources.single().name)
            else context.resources.getQuantityString(R.plurals.share_records_count, uris.size, uris.size)
        withContext(Dispatchers.Main) { context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    suspend fun open(id: Long): RecordResult<Unit> = perform {
        val source = withContext(Dispatchers.IO) { library.shareSources(listOf(id)).single() }
        val uri = uri(source)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri(source.name, uri) }
        withContext(Dispatchers.Main) { context.startActivity(Intent.createChooser(view,
            context.getString(R.string.open_record_with, source.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

private fun audioMime(format: String): String = when (format.lowercase(java.util.Locale.ROOT)) {
    "m4a", "mp4" -> "audio/mp4"
    "mp3" -> "audio/mpeg"
    "3gp", "3gpp" -> "audio/3gpp"
    "amr" -> "audio/amr"
    "awb" -> "audio/amr-wb"
    "aac" -> "audio/aac"
    "wav" -> "audio/wav"
    "ogg", "opus" -> "audio/ogg"
    "flac" -> "audio/flac"
    else -> "audio/*"
}

data class ShareSource(val path: String, val name: String, val format: String)
