package com.dimowner.audiorecorder.v2.app.components

import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A contained line ending at a compact tag; neither the line nor the tag protrudes below it. */
internal fun DrawScope.drawTimelineBoundary(x: Float, color: Color, labelColor: Color, label: String) {
    drawIntoCanvas { drawTimelineBoundary(it.nativeCanvas, size.width, size.height, x, density,
        12.sp.toPx(), color.toArgb(), labelColor.toArgb(), label) }
}
private val boundaryPaint = Paint(Paint.ANTI_ALIAS_FLAG)
internal fun drawTimelineBoundary(canvas: Canvas, width: Float, height: Float, x: Float, density: Float,
    textSize: Float, color: Int, labelColor: Int, label: String) {
    if (x < 0 || x > width || width <= 0 || height < 48 * density) return
    val paint = boundaryPaint
    paint.textSize = textSize; paint.textAlign = Paint.Align.CENTER
    val metrics = paint.fontMetrics
    val tagWidth = maxOf(24 * density, paint.measureText(label) + 8 * density).coerceAtMost(width)
    val tagHeight = maxOf(20 * density, metrics.descent - metrics.ascent + 4 * density)
    val bottom = height - 8 * density
    val top = bottom - tagHeight
    val left = (if (label == "A") x - tagWidth else x).coerceIn(0f, width - tagWidth)
    paint.color = color; paint.strokeWidth = 1.5f * density; paint.style = Paint.Style.FILL
    canvas.drawLine(x.coerceIn(density, width - density), 28 * density,
        x.coerceIn(density, width - density), top, paint)
    canvas.drawRoundRect(left, top, left + tagWidth, bottom, 5 * density, 5 * density, paint)
    paint.color = labelColor
    canvas.drawText(label, left + tagWidth / 2, (top + bottom) / 2 - (metrics.ascent + metrics.descent) / 2, paint)
}
