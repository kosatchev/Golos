/*
 * Copyright 2024 Dmytro Ponomarenko
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.dimowner.audiorecorder.v2.app.settings

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.model.BitRate
import com.dimowner.audiorecorder.v2.data.model.ChannelCount
import com.dimowner.audiorecorder.v2.data.model.NameFormat
import com.dimowner.audiorecorder.v2.data.model.RecordingFormat
import com.dimowner.audiorecorder.v2.data.model.SampleRate

@Composable
internal fun SettingsScreen(onPopBackStack: () -> Unit, showDeletedRecordsScreen: () -> Unit,
    showNameFormatConstructorScreen: () -> Unit, uiState: SettingsState, onAction: (SettingsScreenAction) -> Unit, storageSettings: @Composable () -> Unit = {}) {
    SettingsPage(false, uiState, onAction, onPopBackStack, showNameFormatConstructorScreen, onTrash = showDeletedRecordsScreen, storageSettings = storageSettings)
}

@Composable
internal fun MaxDurationSettingRow(
    currentValue: Int,
    onAction: (SettingsScreenAction) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val showDialog = remember { mutableStateOf(false) }

    // Convert minutes to hours and minutes for display and dialog
    val hours = currentValue / 60
    val minutes = currentValue % 60

    MaxDurationSettingItem(
        currentHours = hours,
        currentMinutes = minutes,
        onClick = { showDialog.value = true },
        modifier = modifier,
        enabled = enabled,
    )

    if (showDialog.value) {
        DurationPickerDialog(
            currentHours = hours,
            currentMinutes = minutes,
            onDismiss = { showDialog.value = false },
            onConfirm = { newHours, newMinutes ->
                val totalMinutes = (newHours * 60) + newMinutes
                onAction(SettingsScreenAction.SetMaxRecordingDuration(totalMinutes))
                showDialog.value = false
            }
        )
    }
}

@Composable
internal fun AuthorNameSettingRow(
    currentAuthorName: String,
    onAction: (SettingsScreenAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val showDialog = remember { mutableStateOf(false) }
    val showInfoDialog = remember { mutableStateOf(false) }

    AuthorNameSettingItem(
        currentAuthorName = currentAuthorName,
        onClick = { showDialog.value = true },
        onClickInfo = { showInfoDialog.value = true },
        modifier = modifier,
    )

    if (showDialog.value) {
        AuthorNameEditDialog(
            currentName = currentAuthorName,
            onDismiss = { showDialog.value = false },
            onConfirm = { newName ->
                onAction(SettingsScreenAction.SetRecordAuthorName(newName))
                showDialog.value = false
            }
        )
    }

    if (showInfoDialog.value) {
        SettingsInfoDialog(showInfoDialog, stringResource(R.string.info_record_author_name))
    }
}

@Composable
fun MaxDurationSettingItem(
    currentHours: Int,
    currentMinutes: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    PreferenceRow(stringResource(R.string.settings_duration_limit), value = formatDurationDisplay(currentHours, currentMinutes),
        icon = R.drawable.ic_access_time, enabled = enabled, modifier = modifier, onClick = onClick)
}

/**
 * Formats a duration specified in hours and minutes into a human-readable string.
 *
 * @param hours The number of hours (0-23)
 * @param minutes The number of minutes (0-59)
 * @return A formatted string like "2h 30m", "5h 0m", "45m", or "0m"
 *
 * Examples:
 * - formatDurationDisplay(2, 30) returns "2h 30m"
 * - formatDurationDisplay(5, 0) returns "5h 0m"
 * - formatDurationDisplay(0, 45) returns "45m"
 * - formatDurationDisplay(0, 0) returns "0m"
 */
@Composable
fun formatDurationDisplay(hours: Int, minutes: Int): String {
    return when {
        hours > 0 && minutes > 0 -> {
            stringResource(R.string.duration_hours_and_minutes, hours, minutes)
        }
        hours > 0 -> {
            stringResource(R.string.duration_hours_and_minutes, hours, minutes)
        }
        minutes > 0 -> {
            stringResource(R.string.duration_minutes, minutes)
        }
        else -> {
            stringResource(R.string.duration_minutes, 0)
        }
    }
}

@Preview
@Composable
fun SettingsScreenPreview() {
    SettingsScreen({}, {}, {}, uiState = SettingsState(
        isDynamicColors = true,
        isDarkTheme = false,
        isKeepScreenOn = false,
        isShowRenameDialog = true,
        isRecordingSettingEditable = true,
        nameFormats = listOf(NameFormatItem(NameFormat.Record, "Name text")),
        selectedNameFormat = NameFormatItem(NameFormat.Record, "Name text"),
        recordingSettings = listOf(RecordingSetting(
                recordingFormat = ChipItem(id = 0, value = RecordingFormat.M4a, name = "M4a", isSelected = true),
                sampleRates = listOf(
                    ChipItem(id = 0, value = SampleRate.SR16000, name = "16 kHz", isSelected = false),
                    ChipItem(id = 0, value = SampleRate.SR22050, name = "22.05 kHz", isSelected = false),
                    ChipItem(id = 0, value = SampleRate.SR32000, name = "32 kHz", isSelected = false),
                    ChipItem(id = 1, value = SampleRate.SR44100, name = "44.1 kHz", isSelected = true),
                    ChipItem(id = 1, value = SampleRate.SR48000, name = "48 kHz", isSelected = false),
                ),
                bitRates = listOf(
                    ChipItem(id = 0, value = BitRate.BR48, name = "48 kbps", isSelected = false),
                    ChipItem(id = 0, value = BitRate.BR96, name = "96 kbps", isSelected = false),
                    ChipItem(id = 1, value = BitRate.BR128, name = "128 kbps", isSelected = true),
                    ChipItem(id = 1, value = BitRate.BR192, name = "192 kbps", isSelected = false),
                ),
                channelCounts = listOf(
                    ChipItem(id = 0, value = ChannelCount.Mono, name = "Mono", isSelected = false),
                    ChipItem(id = 1, value = ChannelCount.Stereo, name = "Stereo", isSelected = true),
                )
            ),
        ),
        sizePerMin = "10",
        recordingSettingsText = "recordingSettingsText",
        totalRecordCount = 10,
        totalRecordDuration = 1000500,
        availableSpaceMills = 1010101010,
        availableSpaceBytes = 2020202020,
        appName = "App Name",
        appVersion = "1.0.0",
        maxRecordingDurationMinutes = 120,
        recordAuthorName = "Author name",
    ), {})
}
