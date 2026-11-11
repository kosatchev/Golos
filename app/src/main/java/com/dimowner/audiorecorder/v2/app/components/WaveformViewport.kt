package com.dimowner.audiorecorder.v2.app.components

import com.dimowner.audiorecorder.AppConstantsV2
import kotlin.math.log2
import kotlin.math.pow

/** Preserve the player's natural density for short records; zoom is additional magnification. */
internal fun waveformViewportDuration(duration: Long, zoomLevel: Float): Double {
    require(duration > 0)
    val scale = if (duration >= AppConstantsV2.SHORT_RECORD) AppConstantsV2.DEFAULT_WIDTH_SCALE.toDouble()
        else duration * (AppConstantsV2.DEFAULT_WIDTH_SCALE.toDouble() / AppConstantsV2.SHORT_RECORD)
    return (duration / scale / 2.0.pow(zoomLevel.toDouble())).coerceAtLeast(100.0.coerceAtMost(duration.toDouble()))
}

internal data class WaveformViewport(val position: Double, val zoomLevel: Float)

/** Keep the audio under the fingers in place while zooming and panning. */
internal fun transformWaveformViewport(duration: Long, position: Double, zoomLevel: Float,
    factor: Float, anchor: Float, pan: Float): WaveformViewport {
    val minimumSpan = minOf(100.0, duration.toDouble())
    val maximumZoom = log2(waveformViewportDuration(duration, 0f) / minimumSpan).toFloat().coerceIn(0f, 20f)
    val nextZoom = (zoomLevel.coerceIn(0f, maximumZoom) + log2(factor.toDouble())).toFloat().coerceIn(0f, maximumZoom)
    val before = waveformViewportDuration(duration, zoomLevel)
    val after = waveformViewportDuration(duration, nextZoom)
    val anchorTime = position + (anchor - 0.5) * before
    val nextPosition = anchorTime - (anchor + pan - 0.5) * after
    return WaveformViewport(nextPosition.coerceIn(0.0, duration.toDouble()), nextZoom)
}
