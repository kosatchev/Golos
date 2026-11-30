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
internal fun DrawScope.drawTimelineBoundary(x: Float, color: Color, labelColor: Color, label: String, bounds: MarkerRect? = null) {
    drawIntoCanvas { drawTimelineBoundary(it.nativeCanvas, size.width, size.height, x, density,
        12.sp.toPx(), color.toArgb(), labelColor.toArgb(), label, bounds) }
}
private val boundaryPaint = Paint(Paint.ANTI_ALIAS_FLAG)
internal fun drawTimelineBoundary(canvas: Canvas, width: Float, height: Float, x: Float, density: Float,
    textSize: Float, color: Int, labelColor: Int, label: String, bounds: MarkerRect? = null) {
    if (x < 0 || x > width || width <= 0 || height < 48 * density) return
    val paint = boundaryPaint
    paint.textSize = textSize; paint.textAlign = Paint.Align.CENTER
    val metrics = paint.fontMetrics
    val tagWidth = maxOf(24 * density, paint.measureText(label) + 8 * density).coerceAtMost(width)
    val tagHeight = maxOf(20 * density, metrics.descent - metrics.ascent + 4 * density)
    val rect = bounds ?: boundaryRect(width, height, x, density, tagWidth, tagHeight, label == "A")
    val bottom = rect.bottom; val top = rect.top; val left = rect.left
    paint.color = color; paint.strokeWidth = 1.5f * density; paint.style = Paint.Style.FILL
    canvas.drawLine(x.coerceIn(density, width - density), 28 * density,
        x.coerceIn(density, width - density), top, paint)
    val lineX = x.coerceIn(density, width - density)
    canvas.drawLine(lineX, top, lineX.coerceIn(rect.left, rect.right), top, paint)
    canvas.drawRoundRect(left, top, rect.right, bottom, 5 * density, 5 * density, paint)
    paint.color = labelColor
    canvas.drawText(label, (rect.left + rect.right) / 2, (top + bottom) / 2 - (metrics.ascent + metrics.descent) / 2, paint)
}
