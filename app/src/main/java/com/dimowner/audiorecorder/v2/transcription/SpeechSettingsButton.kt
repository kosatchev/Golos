package com.dimowner.audiorecorder.v2.transcription

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dimowner.audiorecorder.R

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun SpeechSettingsButton(enabled: Boolean) {
    val context = LocalContext.current
    var show by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(SpeechOptions.read(context)) }
    val title = stringResource(R.string.speech_settings)
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(title) } }, state = rememberTooltipState()) {
        IconButton(enabled = enabled, onClick = { draft = SpeechOptions.read(context); show = true }) {
            Icon(Icons.Outlined.Tune, title)
        }
    }
    if (show) AlertDialog(onDismissRequest = { show = false }, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.speech_model_hint, RecognitionModel.bundled.displayName), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(if (RecognitionModel.bundled == RecognitionModel.GIGAAM) R.string.speech_gigaam_hint else R.string.speech_parakeet_hint),
                style = MaterialTheme.typography.bodySmall)
            for (backend in listOf("cpu", "vulkan")) {
                val available = enabled && (backend == "cpu" || Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a")
                Row(Modifier.fillMaxWidth().clickable(available) { draft = draft.copy(backend = backend) },
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = draft.backend == backend, enabled = available,
                        onClick = { draft = draft.copy(backend = backend) })
                    Text(stringResource(if (backend == "cpu") R.string.speech_cpu else R.string.speech_vulkan))
                }
            }
            Text(stringResource(R.string.speech_threads))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (threads in listOf(2, 4, 6)) FilterChip(selected = draft.threads == threads, enabled = enabled,
                    onClick = { draft = draft.copy(threads = threads) }, label = { Text(threads.toString()) })
            }
            Text(stringResource(R.string.speech_backend_hint), style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(enabled = enabled, onClick = { draft.save(context); show = false }) { Text(stringResource(R.string.library_done)) } },
        dismissButton = { TextButton(onClick = { show = false }) { Text(stringResource(R.string.library_cancel)) } })
}
