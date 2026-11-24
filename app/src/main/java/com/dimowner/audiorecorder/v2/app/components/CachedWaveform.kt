package com.dimowner.audiorecorder.v2.app.components

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.ceil
import kotlin.math.floor

/** Immutable, tiled geometry. Build once; scrolling and zoom only transform visible tiles. */
class CachedWaveform(amplitudes: IntArray) {
    val sampleCount = amplitudes.size
    private val tiles = Array((sampleCount + TILE_SAMPLES - 1) / TILE_SAMPLES) { tile ->
        Path().apply {
            val first = tile * TILE_SAMPLES
            for (sample in first until minOf(first + TILE_SAMPLES, sampleCount)) {
                val amplitude = amplitudes[sample].coerceIn(0, 32767) / 32767f
                if (amplitude > 0f) {
                    // addRect uses Android's integer Region fast path before scaling, losing
                    // fractional amplitudes. An explicit contour keeps their original height.
                    moveTo(sample.toFloat(), -amplitude)
                    lineTo(sample + 1f, -amplitude)
                    lineTo(sample + 1f, amplitude)
                    lineTo(sample.toFloat(), amplitude)
                    close()
                }
            }
        }
    }
    private val paint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = false }

    fun draw(canvas: Canvas, shift: Float, width: Float, canvasWidth: Float,
        centerY: Float, amplitudeHeight: Float, color: Int, amplitudeScale: Float = 1f) {
        if (sampleCount == 0 || width <= 0f || !width.isFinite() || amplitudeHeight <= 0f) return
        val sampleWidth = width / sampleCount
        val first = floor(-shift / sampleWidth / TILE_SAMPLES).toInt().coerceAtLeast(0)
        val last = ceil((canvasWidth - shift) / sampleWidth / TILE_SAMPLES).toInt().coerceAtMost(tiles.size)
        if (last <= first) return
        paint.color = color
        val save = canvas.save()
        try {
            canvas.clipRect(0f, centerY - amplitudeHeight - 1f, canvasWidth, centerY + amplitudeHeight + 1f)
            canvas.translate(shift, centerY)
            canvas.scale(sampleWidth, amplitudeHeight * amplitudeScale)
            for (tile in first until last) canvas.drawPath(tiles[tile], paint)
        } finally { canvas.restoreToCount(save) }
        // Match the player's two-pixel baseline without amplifying quiet samples.
        canvas.drawRect(shift.coerceAtLeast(0f), centerY - 1f,
            (shift + width).coerceAtMost(canvasWidth), centerY + 1f, paint)
    }

    private companion object { const val TILE_SAMPLES = 512 }
}
