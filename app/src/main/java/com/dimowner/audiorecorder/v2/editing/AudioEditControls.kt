package com.dimowner.audiorecorder.v2.editing

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.transcription.TranscriptionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import javax.inject.Inject

@HiltViewModel
class AudioEditViewModel @Inject constructor(application: Application, val status: AudioEditStatus,
    private val database: AppDatabase, private val speech: TranscriptionRepository, saved: androidx.lifecycle.SavedStateHandle) : AndroidViewModel(application) {
    private val completion = EditCompletion(saved)
    fun takeCompletedResult() = completion.take(status.state.value)
    suspend fun hasOriginal(path: String): Boolean = withContext(Dispatchers.IO) {
        database.recordDao().getIdByPath(path)?.let { database.editDao().origin(it) != null } == true
    }
    fun start(path: String, at: Long, action: AudioEditAction, end: Long? = null, splitNames: List<String>? = null, sourceStart: Long = 0, segments: String? = null, transcribe: Boolean = false, output: AudioEditOutput = AudioEditOutput.AUTO, prepare: suspend () -> Unit = {}) {
        val revision = status.state.value.revision
        val operation = status.begin() ?: return
        completion.started(revision)
        viewModelScope.launch {
            try {
                prepare()
                val id = withContext(Dispatchers.IO) {
                    val id = requireNotNull(database.recordDao().getIdByPath(path))
                    speech.cancel(id); id
                }
                operation.check()
                AudioEditService.request(getApplication(), id, at, action, end, splitNames, sourceStart, segments, transcribe, output)
            } catch (cancel: CancellationException) {
                completion.failed()
                status.state.update { it.copy(busy = false) }
                throw cancel
            } catch (failure: Exception) {
                completion.failed()
                status.state.update { it.copy(busy = false, error = getApplication<Application>().getString(R.string.edit_failed)) }
            }
        }
    }
    fun dismissError() { status.state.update { it.copy(error = "") } }
    fun cancel() {
        status.cancel()
        if (status.state.value.phase == AudioEditPhase.CANCELLING) completion.failed()
    }
}

@Composable
fun AudioEditFeedback(onChanged: () -> Unit) {
    if (LocalInspectionMode.current) return
    val vm: AudioEditViewModel = hiltViewModel()
    val state by vm.status.state.collectAsStateWithLifecycle()
    var observedRevision by remember { mutableLongStateOf(state.revision) }
    LaunchedEffect(state.revision) { if (state.revision != observedRevision) { observedRevision = state.revision; onChanged() } }
    if (state.busy) AlertDialog(onDismissRequest = {}, text = { Column {
        Text(stringResource(when (state.phase) {
            AudioEditPhase.PREPARING -> R.string.edit_working
            AudioEditPhase.CANCELLING -> R.string.edit_cancelling
            AudioEditPhase.FINISHING -> R.string.edit_finishing
        })); LinearProgressIndicator(Modifier.fillMaxWidth())
    } }, confirmButton = { TextButton(onClick = vm::cancel, enabled = state.phase == AudioEditPhase.PREPARING) { Text(stringResource(R.string.transcription_cancel)) } })
    if (state.error.isNotEmpty()) AlertDialog(onDismissRequest = vm::dismissError,
        text = { Text(state.error) }, confirmButton = { TextButton(onClick = vm::dismissError) { Text(stringResource(R.string.library_done)) } })
}

