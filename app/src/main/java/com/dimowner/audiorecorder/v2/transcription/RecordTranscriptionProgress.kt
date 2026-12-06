package com.dimowner.audiorecorder.v2.transcription

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The exact same Material3 strip is used in file rows, the player and the editor. */
@Composable
fun RecordTranscriptionProgress(progress: Float?, preparing: Boolean) {
    if (progress == null) return
    Box(Modifier.fillMaxWidth().height(2.dp).testTag("record-transcription-progress")) {
        if (preparing) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        else LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(2.dp))
    }
}

@Composable
fun CurrentRecordTranscriptionProgress(recordId: Long, status: TranscriptStatus?) {
    val current = status?.takeIf { it.recordId == recordId && it.active }
    RecordTranscriptionProgress(current?.progress?.div(100f), current?.phase?.endsWith("preparing") == true)
}

@Composable
internal fun rememberRecordTranscriptionStatus(recordId: Long, presentation: TranscriptionPresentation?): TranscriptStatus? {
    val flow = remember(recordId, presentation) { if (recordId >= 0) presentation?.observeStatus(recordId) else null }
    val value = flow?.collectAsStateWithLifecycle(initialValue = null)?.value
    return value?.takeIf { it.recordId == recordId }
}
