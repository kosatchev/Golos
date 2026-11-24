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

data class TranscriptFileReplacement(val recordId: Long, val file: TranscriptFileSaveResult.Conflict)

@HiltViewModel
class TranscriptionViewModel @Inject constructor(application: Application, val repository: TranscriptionRepository) : AndroidViewModel(application) {
    var error by mutableStateOf("")
        private set
    var fileReplacement by mutableStateOf<TranscriptFileReplacement?>(null)
        private set
    private fun action(block: suspend () -> Unit) {
        viewModelScope.launch {
            try { withContext(Dispatchers.IO) { block() }
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) { timber.log.Timber.w(failure); error = getApplication<Application>().getString(R.string.transcription_failed) }
        }
    }
    fun start(id: Long) = action {
        if (!repository.enqueue(id)) return@action
        repository.diagnostics.event("record=$id: service requested")
        repository.watchServiceStart()
        val requested = withContext(Dispatchers.Main) { TranscriptionService.request(getApplication()) }
        if (!requested) { repository.startFailed(); throw IllegalStateException("Foreground start refused") }
    }
    fun deleteText(id: Long) = action { repository.deleteText(id) }
    fun cancel(id: Long) = action { repository.cancel(id) }
    fun cancelAll() = action { repository.cancelAll() }
    fun retryFile(id: Long, replaceExisting: String? = null) = action {
        val result = repository.retryFile(id, replaceExisting)
        withContext(Dispatchers.Main) {
            fileReplacement = if (result is TranscriptFileSaveResult.Conflict) TranscriptFileReplacement(id, result) else null
        }
    }
    fun dismissFileReplacement() { fileReplacement = null }
    fun replaceFile() {
        val replacement = fileReplacement ?: return
        fileReplacement = null
        retryFile(replacement.recordId, replacement.file.path)
    }
    fun keepExistingFile() {
        val replacement = fileReplacement ?: return
        fileReplacement = null
        action {
            val result = repository.keepExistingFile(replacement.recordId, replacement.file.path)
            withContext(Dispatchers.Main) {
                fileReplacement = if (result is TranscriptFileSaveResult.Conflict) TranscriptFileReplacement(replacement.recordId, result) else null
            }
        }
    }
    suspend fun read(id: Long) = withContext(Dispatchers.IO) { repository.read(id) }
    fun dismissError() { error = "" }
    fun exportDiagnostics(context: Context) {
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
    fun export(context: Context, id: Long, name: String) {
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

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun TranscriptionRecordAction(status: TranscriptStatus?, enabled: Boolean, onRead: () -> Unit, onStart: () -> Unit, onCancel: () -> Unit,
    expanded: Boolean = false) {
    val active = status?.active == true
    val ready = status?.state == Transcript.DONE
    val description = stringResource(when { ready && expanded -> R.string.transcription_collapse; ready -> R.string.transcription_read; active -> R.string.transcription_cancel; else -> R.string.transcription_recognize })
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(description) } }, state = rememberTooltipState()) {
        IconButton(onClick = when { ready -> onRead; active -> onCancel; else -> onStart }, enabled = enabled || active) {
            when {
                ready -> Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.Description, description,
                    tint = if (expanded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                active -> Icon(Icons.Outlined.Close, description, tint = MaterialTheme.colorScheme.error)
                else -> Icon(painterResource(R.drawable.ic_transcribe), description, tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
fun TranscriptTextPanel(id: Long, name: String, vm: TranscriptionViewModel) {
    var text by remember(id) { mutableStateOf<String?>(null) }
    var failed by remember(id) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(id) {
        try { text = vm.read(id) } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { failed = true }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null && text != null) scope.launch(Dispatchers.IO) {
            try { context.contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter(Charsets.UTF_8).use { it.write(text!!) }
            } catch (error: Exception) { withContext(Dispatchers.Main) { failed = true } }
        }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        if (text == null && !failed) LinearProgressIndicator(Modifier.fillMaxWidth())
        text?.let {
            TranscriptReadingArea(it)
            Row(Modifier.padding(horizontal = 8.dp)) {
                TranscriptIconAction(stringResource(R.string.transcription_share), { vm.export(context, id, name) }) { Icon(Icons.Outlined.Share, stringResource(R.string.transcription_share)) }
                TranscriptIconAction(stringResource(R.string.transcription_save), { save.launch("$name.txt") }) { Icon(Icons.Outlined.SaveAlt, stringResource(R.string.transcription_save)) }
            }
        }
        if (failed) Text(stringResource(R.string.transcription_export_failed), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun TranscriptReadingArea(text: String) {
    val scroll = rememberScrollState()
    val accent = MaterialTheme.colorScheme.primary.copy(alpha = 0.07f)
    val thumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    Box(Modifier.fillMaxWidth().background(accent).heightIn(min = 48.dp, max = 280.dp)) {
        SelectionContainer {
            Text(text.ifBlank { stringResource(R.string.transcription_no_speech) },
                modifier = Modifier.fillMaxWidth().verticalScroll(scroll).padding(start = 12.dp, end = 20.dp, top = 10.dp, bottom = 10.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        if (scroll.maxValue > 0) Canvas(Modifier.matchParentSize().padding(end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            val viewport = scroll.viewportSize.toFloat()
            val fraction = viewport / (viewport + scroll.maxValue).coerceAtLeast(1f)
            val height = (size.height * fraction).coerceIn(16.dp.toPx().coerceAtMost(size.height), size.height)
            val y = (size.height - height) * scroll.value.toFloat() / scroll.maxValue
            drawRoundRect(thumbColor, Offset(size.width - 2.dp.toPx(), y), Size(2.dp.toPx(), height), CornerRadius(1.dp.toPx()))
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun TranscriptIconAction(label: String, onClick: () -> Unit, icon: @Composable () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        IconButton(onClick = onClick) { icon() }
    }
}

@Composable
fun RecordTranscript(id: Long, vm: TranscriptionViewModel?, content: @Composable (TranscriptStatus?) -> Unit) {
    val flow = remember(id, vm) { vm?.repository?.observeStatus(id) }
    val status = flow?.collectAsState(initial = null)?.value
    content(status)
}

@Composable
fun TranscriptionQueueStrip(vm: TranscriptionViewModel?) {
    if (vm == null) return
    TranscriptFileReplacementDialog(vm)
    val state by vm.repository.overview.collectAsState()
    val context = LocalContext.current
    if (state.showDiagnostics) TextButton(onClick = { vm.exportDiagnostics(context) }) { Text(stringResource(R.string.transcription_diagnostics)) }
    state.progress?.let { progress ->
        if (state.preparing) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(2.dp))
    }
}

@Composable
private fun TranscriptFileReplacementDialog(vm: TranscriptionViewModel) {
    val replacement = vm.fileReplacement ?: return
    AlertDialog(onDismissRequest = vm::dismissFileReplacement,
        title = { Text(stringResource(R.string.transcription_replace_title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.transcription_replace_help, replacement.file.fileName))
            TextButton(onClick = vm::keepExistingFile) {
                Text(stringResource(R.string.transcription_keep_existing))
            }
        } },
        confirmButton = { TextButton(onClick = vm::replaceFile) {
            Text(stringResource(R.string.transcription_replace_file))
        } },
        dismissButton = { TextButton(onClick = vm::dismissFileReplacement) { Text(stringResource(R.string.editor_cancel)) } })
}

@Composable
fun TranscriptionQueueSettings(vm: TranscriptionViewModel?, enabled: Boolean) {
    if (vm == null) return
    val state by vm.repository.overview.collectAsState()
    SpeechSettingsButton(enabled && !state.active)
}

@Composable
fun TranscriptionCancelButton(vm: TranscriptionViewModel?) {
    if (vm == null) return
    val state by vm.repository.overview.collectAsState()
    if (state.active) IconButton(onClick = vm::cancelAll) {
        Icon(painterResource(R.drawable.ic_stop), stringResource(R.string.transcription_cancel_all))
    }
}
