/*
 * Copyright 2026 Dmytro Ponomarenko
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
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.tooling.preview.Preview
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.model.BitRate
import com.dimowner.audiorecorder.v2.data.model.ChannelCount
import com.dimowner.audiorecorder.v2.data.model.RecordingFormat
import com.dimowner.audiorecorder.v2.data.model.SampleRate

@Composable
internal fun RecordSettingsPanel(
    recordingSettings: List<RecordingSetting>,
    enabled: Boolean,
    onAction: (SettingsScreenAction) -> Unit,
    onShowInfo: (AnnotatedString) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected = recordingSettings.firstOrNull { it.recordingFormat.isSelected }
    Column(modifier = modifier) {
        val formatInfo = htmlStringResources(R.string.info_format_m4a_html, R.string.info_format_wav_html, R.string.info_format_3gp_html)
        PreferenceSegments(stringResource(R.string.recording_format), selected?.recordingFormat?.value,
            recordingSettings.map { PreferenceOption(it.recordingFormat.value, it.recordingFormat.name) }, enabled,
            onInfo = { onShowInfo(formatInfo) }, onSelect = { onAction(SettingsScreenAction.SelectRecordingFormat(it)) })
        val channelsInfo = htmlStringResource(R.string.info_channels_html)
        val channels = selected?.channelCounts.orEmpty().sortedBy { if (it.value == ChannelCount.Mono) 0 else 1 }
        if (channels.isNotEmpty()) PreferenceSegments(stringResource(R.string.channels), channels.firstOrNull { it.isSelected }?.value,
            channels.map { PreferenceOption(it.value, it.name) }, enabled, onInfo = { onShowInfo(channelsInfo) },
            onSelect = { onAction(SettingsScreenAction.SelectChannelCount(it)) })
        val frequencyInfo = htmlStringResources(R.string.info_frequency_header_html, R.string.info_frequency_48khz_html,
            R.string.info_frequency_44_1khz_html, R.string.info_frequency_22khz_html, R.string.info_frequency_8khz_html)
        val rates = selected?.sampleRates.orEmpty()
        PreferenceChoice(stringResource(R.string.sample_rate), rates.firstOrNull { it.isSelected }?.value,
            rates.map { PreferenceOption(it.value, it.name) }, enabled = enabled, onInfo = { onShowInfo(frequencyInfo) },
            onSelect = { onAction(SettingsScreenAction.SelectSampleRate(it)) })
        val bitrates = selected?.bitRates.orEmpty()
        if (bitrates.isNotEmpty()) {
            val bitrateInfo = htmlStringResources(R.string.info_bitrate_header_html, R.string.info_bitrate_256kbps_html,
                R.string.info_bitrate_192kbps_html, R.string.info_bitrate_128kbps_html, R.string.info_bitrate_96kbps_html, R.string.info_bitrate_48kbps_html)
            PreferenceChoice(stringResource(R.string.bitrate), bitrates.firstOrNull { it.isSelected }?.value,
                bitrates.map { PreferenceOption(it.value, it.name) }, enabled = enabled, onInfo = { onShowInfo(bitrateInfo) },
                onSelect = { onAction(SettingsScreenAction.SelectBitrate(it)) })
        }
    }
}

@Preview(showBackground = true)
@Composable
fun RecordSettingsPanelPreview() {
    RecordSettingsPanel(
        recordingSettings = listOf(
            RecordingSetting(
                recordingFormat = ChipItem(id = 0, value = RecordingFormat.M4a, name = "M4a", isSelected = true),
                sampleRates = listOf(
                    ChipItem(id = 0, value = SampleRate.SR32000, name = "32 kHz", isSelected = false),
                    ChipItem(id = 1, value = SampleRate.SR44100, name = "44.1 kHz", isSelected = true),
                    ChipItem(id = 2, value = SampleRate.SR48000, name = "48 kHz", isSelected = false),
                ),
                bitRates = listOf(
                    ChipItem(id = 0, value = BitRate.BR96, name = "96 kbps", isSelected = false),
                    ChipItem(id = 1, value = BitRate.BR128, name = "128 kbps", isSelected = true),
                    ChipItem(id = 2, value = BitRate.BR192, name = "192 kbps", isSelected = false),
                ),
                channelCounts = listOf(
                    ChipItem(id = 0, value = ChannelCount.Mono, name = "Mono", isSelected = false),
                    ChipItem(id = 1, value = ChannelCount.Stereo, name = "Stereo", isSelected = true),
                )
            ),
        ),
        enabled = true,
        onAction = {},
        onShowInfo = {},
    )
}
