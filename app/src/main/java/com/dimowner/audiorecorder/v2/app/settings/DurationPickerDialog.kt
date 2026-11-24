package com.dimowner.audiorecorder.v2.app.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dimowner.audiorecorder.R

internal const val MAX_DURATION_MINUTES = 23 * 60 + 59
internal fun parseDurationMinutes(hours: String, minutes: String): Int? {
    val h = if (hours.isBlank()) 0 else hours.toIntOrNull() ?: return null
    val m = if (minutes.isBlank()) 0 else minutes.toIntOrNull() ?: return null
    if (h !in 0..23 || m !in 0..59) return null
    return (h * 60 + m).takeIf { it in 1..MAX_DURATION_MINUTES }
}

@Composable
fun DurationPickerDialog(currentHours: Int, currentMinutes: Int, onDismiss: () -> Unit,
    onConfirm: (hours: Int, minutes: Int) -> Unit) {
    var hours by rememberSaveable(currentHours) { mutableStateOf(currentHours.toString()) }
    var minutes by rememberSaveable(currentMinutes) { mutableStateOf(currentMinutes.toString()) }
    val duration = parseDurationMinutes(hours, minutes)
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.settings_duration_limit)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(hours, { hours = it }, Modifier.weight(1f), singleLine = true,
                    label = { Text(stringResource(R.string.settings_hours)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(minutes, { minutes = it }, Modifier.weight(1f), singleLine = true,
                    label = { Text(stringResource(R.string.settings_minutes)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            if (duration == null) Text(stringResource(R.string.settings_duration_invalid), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
            else if (isDurationLongerThanTwoHours(duration / 60, duration % 60))
                Text(stringResource(R.string.warning_duration_limit_recommended), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
        } }, confirmButton = { TextButton(onClick = { duration?.let { onConfirm(it / 60, it % 60) } }, enabled = duration != null) {
            Text(stringResource(R.string.btn_apply))
        } }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.btn_cancel)) } })
}
