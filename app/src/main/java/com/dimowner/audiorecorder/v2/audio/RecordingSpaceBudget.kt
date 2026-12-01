package com.dimowner.audiorecorder.v2.audio

import com.dimowner.audiorecorder.AppConstants
import com.dimowner.audiorecorder.v2.data.model.RecordingFormat

internal object RecordingSpaceBudget {
    private const val MINIMUM_SECONDS = AppConstants.MIN_REMAIN_RECORDING_TIME / 1000
    fun enough(seconds: Long) = seconds >= MINIMUM_SECONDS

    fun seconds(bytes: Long, format: RecordingFormat, sampleRate: Int, bitrate: Int, channels: Int): Long {
        val bytesPerSecond = if (format == RecordingFormat.Wav) sampleRate.toLong() * channels * 2 else bitrate / 8L
        return if (bytesPerSecond > 0) bytes.coerceAtLeast(0) / bytesPerSecond else Long.MAX_VALUE
    }
}
