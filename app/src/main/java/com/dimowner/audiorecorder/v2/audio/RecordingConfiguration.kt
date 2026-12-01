package com.dimowner.audiorecorder.v2.audio

import com.dimowner.audiorecorder.v2.DefaultValues
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.model.AudioSource
import com.dimowner.audiorecorder.v2.data.model.RecordingFormat

/** A part rollover reuses the recorder and projection selected for the original start. */
internal data class RecordingConfiguration(val format: RecordingFormat, val source: AudioSource,
    val sampleRate: Int, val bitrate: Int, val channels: Int, val maxDuration: Int) {
    companion object {
        fun capture(prefs: PrefsV2): RecordingConfiguration {
            val source = prefs.settingAudioSource
            val selected = prefs.settingRecordingFormat
            val format = if (source.isSystemAudio && selected == RecordingFormat.ThreeGp)
                DefaultValues.DefaultRecordingFormat else selected
            return RecordingConfiguration(format, source, prefs.settingSampleRate.value,
                prefs.settingBitrate.value, prefs.settingChannelCount.value, prefs.maxRecordingDurationMills)
        }
    }
}
