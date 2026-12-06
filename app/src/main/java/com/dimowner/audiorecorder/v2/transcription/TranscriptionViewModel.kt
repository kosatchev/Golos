package com.dimowner.audiorecorder.v2.transcription

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dimowner.audiorecorder.R
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import java.io.File
import javax.inject.Inject

@HiltViewModel
class TranscriptionViewModel @Inject constructor(application: Application, private val repository: TranscriptionRepository) : AndroidViewModel(application), TranscriptionPresentation {
    override var error by mutableStateOf("")
        private set
    override var fileReplacement by mutableStateOf<TranscriptFileReplacement?>(null)
        private set
    private fun action(block: suspend () -> Unit) {
        viewModelScope.launch {
            try { withContext(Dispatchers.IO) { block() }
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) { timber.log.Timber.w(failure); error = getApplication<Application>().getString(R.string.transcription_failed) }
        }
    }
    override fun start(id: Long, force: Boolean) = action {
        if (!repository.enqueue(id, force)) return@action
        repository.diagnostics.event("record=$id: service requested")
        repository.watchServiceStart()
        val requested = withContext(Dispatchers.Main) { TranscriptionService.request(getApplication()) }
        if (!requested) { repository.startFailed(); throw IllegalStateException("Foreground start refused") }
    }
    override fun startFragment(source: com.dimowner.audiorecorder.v2.editing.AudioEditSource,
        selected: List<com.dimowner.audiorecorder.v2.editing.AudioSegment>) = action {
        if (!repository.enqueueFragment(source, selected)) return@action
        repository.watchServiceStart()
        val requested = withContext(Dispatchers.Main) { TranscriptionService.request(getApplication()) }
        if (!requested) { repository.startFailed(); throw IllegalStateException("Foreground start refused") }
    }
    override fun deleteText(id: Long) = action { repository.deleteText(id) }
    override fun cancel(id: Long) = action { repository.cancel(id) }
    override fun cancelAll() = action { repository.cancelAll() }
    override fun retryFile(id: Long, replaceExisting: String?) = action {
        val result = repository.retryFile(id, replaceExisting)
        withContext(Dispatchers.Main) {
            fileReplacement = if (result is TranscriptFileSaveResult.Conflict) TranscriptFileReplacement(id, result) else null
        }
    }
    override fun dismissFileReplacement() { fileReplacement = null }
    override fun replaceFile() {
        val replacement = fileReplacement ?: return
        fileReplacement = null
        retryFile(replacement.recordId, replacement.file.path)
    }
    override fun keepExistingFile() {
        val replacement = fileReplacement ?: return
        fileReplacement = null
        action {
            val result = repository.keepExistingFile(replacement.recordId, replacement.file.path)
            withContext(Dispatchers.Main) {
                fileReplacement = if (result is TranscriptFileSaveResult.Conflict) TranscriptFileReplacement(replacement.recordId, result) else null
            }
        }
    }
    override val overview get() = repository.overview
    override fun observeStatus(id: Long) = repository.observeStatus(id)
    override fun observeTranscript(id: Long) = repository.observeTranscript(id)
    override suspend fun readTimed(id: Long) = withContext(Dispatchers.IO) { repository.readTimed(id) }
    override fun saveText(id: Long, uri: android.net.Uri) = action {
        val text = repository.read(id)
        val resolver = getApplication<Application>().contentResolver
        requireNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use { it.write(text) }
    }
    override suspend fun read(id: Long) = withContext(Dispatchers.IO) { repository.read(id) }
    override fun dismissError() { error = "" }
    override fun exportDiagnostics(context: Context) {
        viewModelScope.launch {
            try {
            val file = withContext(Dispatchers.IO) {
                File(context.cacheDir, "transcript-share").mkdirs()
                File(context.cacheDir, "transcript-share/transcription-diagnostics.txt").apply { writeText(repository.diagnostics.read()) }
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.app_file_provider", file)
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("diagnostics", uri) }
            context.startActivity(Intent.createChooser(send, context.getString(R.string.transcription_diagnostics)))
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) {
                repository.diagnostics.event("diagnostics export failed", failure)
                error = context.getString(R.string.transcription_export_failed)
            }
        }
    }
    override fun export(context: Context, id: Long, name: String) {
        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val directory = File(context.cacheDir, "transcript-share/$id").apply { mkdirs() }
                    File(directory, name.replace('/', '_').replace('\\', '_') + ".txt").apply { writeText(repository.read(id), Charsets.UTF_8) }
                }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.app_file_provider", file)
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TITLE, name)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri(name, uri)
                context.startActivity(Intent.createChooser(send, context.getString(R.string.transcription_share)))
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) { error = context.getString(R.string.transcription_export_failed) }
        }
    }
}

