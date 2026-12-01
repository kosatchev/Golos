package com.dimowner.audiorecorder.v2.data.model

import com.dimowner.audiorecorder.v2.audio.AudioFileMetadata

/** Audio fields owned by recording finalization, independent of user/library metadata. */
data class RecordedAudioMetadata(val duration: Long, val format: String, val size: Long,
    val sampleRate: Int, val channelCount: Int, val bitrate: Int)

fun AudioFileMetadata.recordedAudioMetadata() = RecordedAudioMetadata(
    (duration / 1000).coerceAtLeast(0), format, size, sampleRate, channelCount,
    if (format.convertToRecordingFormat()?.hasBitrate == true) bitrate else 0,
)
