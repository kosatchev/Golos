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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.model.BitRate
import com.dimowner.audiorecorder.v2.data.model.ChannelCount
import com.dimowner.audiorecorder.v2.data.model.NameFormat
import com.dimowner.audiorecorder.v2.data.model.RecordingFormat
import com.dimowner.audiorecorder.v2.data.model.SampleRate

@Composable
internal fun WelcomeSetupSettingsScreen(onPopBackStack: () -> Unit, onApplySettings: () -> Unit,
    showNameFormatConstructorScreen: () -> Unit, uiState: SettingsState, onAction: (SettingsScreenAction) -> Unit, storageSettings: @Composable () -> Unit = {}) {
    SettingsPage(true, uiState, onAction, onPopBackStack, showNameFormatConstructorScreen, onFinishSetup = onApplySettings, storageSettings = storageSettings)
}

@Composable
fun RecordingFormat.toFormatInfo(): String {
    return when (this) {
        RecordingFormat.M4a -> stringResource(id = R.string.info_m4a)
        RecordingFormat.Wav -> stringResource(id = R.string.info_wav)
        RecordingFormat.ThreeGp -> stringResource(id = R.string.info_3gp)
    }
}

@Preview
@Composable
fun WelcomeSetupSettingsScreenPreview() {
    WelcomeSetupSettingsScreen({}, {}, {}, uiState = SettingsState(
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
        recordAuthorName = "Author"
    ), {})
}
