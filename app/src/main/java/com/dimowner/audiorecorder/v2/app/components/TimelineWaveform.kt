package com.dimowner.audiorecorder.v2.app.components

import androidx.compose.runtime.setValue
import androidx.core.graphics.withSave
import androidx.core.graphics.withClip
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.transcription.AudioBookmark
import com.dimowner.audiorecorder.v2.editing.*
import com.dimowner.audiorecorder.v2.app.home.formatPlaybackPosition
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sign

internal data class TimelineWaveformState(
    val sourceDuration: Long, val duration: Long, val position: Long, val zoomLevel: Float,
    val start: Long?, val end: Long?, val waveform: CachedWaveform?, val segments: List<AudioSegment>,
    val splitPosition: Long? = null, val shadeSelection: Boolean = false,
    val bookmarks: List<AudioBookmark> = emptyList(),
)

@Composable
internal fun TimelineWaveform(state: TimelineWaveformState, enabled: Boolean, height: Dp,
    onSeek: (Long) -> Unit, onStart: (Long) -> Unit, onEnd: (Long) -> Unit,
    onViewport: (Long, Float) -> Unit,
    onSelectionGestureStart: () -> Unit = {}, onSelectionGestureEnd: () -> Unit = {}, onScrubStart: () -> Unit = {}, onScrubEnd: (Long) -> Unit = {}, onTap: (Long, Boolean) -> Unit = { time, _ -> onSeek(time) },
    onBookmark: (AudioBookmark?, Boolean) -> Unit = { _, _ -> }) {
    val duration = state.duration
    val selectionStart = state.start ?: 0L
    val selectionEnd = state.end ?: duration
    val latest by rememberUpdatedState(state)
    val bookmarkAction by rememberUpdatedState(onBookmark)
    val span = waveformViewportDuration(duration, state.zoomLevel)
    val waveformColor = MaterialTheme.colorScheme.primary
    val startColor = MaterialTheme.colorScheme.primary
    val endColor = MaterialTheme.colorScheme.tertiary
    val startLabel = MaterialTheme.colorScheme.onPrimary
    val endLabel = MaterialTheme.colorScheme.onTertiary
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridColor = MaterialTheme.colorScheme.secondary
    val bookmarkColor = MaterialTheme.colorScheme.tertiaryContainer
    val bookmarkLabelColor = MaterialTheme.colorScheme.onTertiaryContainer
    val bookmarkDescription = stringResource(R.string.bookmarks_title)
    val bookmarkPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val cutColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    val cursorColor = colorResource(R.color.md_yellow_A700)
    val density = LocalDensity.current
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    paint.textSize = with(density) { 14.sp.toPx() }
    paint.color = labelColor.toArgb()
    val description = stringResource(R.string.editor_waveform)
    val zoomIn = stringResource(R.string.editor_zoom_in)
    val zoomOut = stringResource(R.string.editor_zoom_out)
    val zoomText = stringResource(R.string.editor_zoom_value, "%.1f".format(2.0.pow(state.zoomLevel.toDouble())))
    val positionText = formatPlaybackPosition(state.position, duration >= 3_600_000)
    Canvas(Modifier.fillMaxWidth().height(height).clipToBounds()
        .semantics {
            contentDescription = description
            stateDescription = "$positionText, $zoomText"
            progressBarRangeInfo = ProgressBarRangeInfo(state.position.toFloat(), 0f..duration.toFloat())
            if (enabled) {
                setProgress { onSeek(it.toLong()); true }
                customActions = listOf(
                    CustomAccessibilityAction(zoomIn) {
                        val view = transformWaveformViewport(duration, latest.position.toDouble(), latest.zoomLevel, 2f, 0.5f, 0f)
                        onViewport(view.position.roundToLong(), view.zoomLevel); true
                    },
                    CustomAccessibilityAction(zoomOut) {
                        val view = transformWaveformViewport(duration, latest.position.toDouble(), latest.zoomLevel, 0.5f, 0.5f, 0f)
                        onViewport(view.position.roundToLong(), view.zoomLevel); true
                    }) + if (state.bookmarks.isNotEmpty()) listOf(CustomAccessibilityAction(bookmarkDescription) {
                        bookmarkAction(null, false); true
                    }) else emptyList()
            }
        }
        .pointerInput(enabled, duration) {
            if (!enabled || size.width <= 0) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown()
                val initial = latest
                val rangeStart = initial.start ?: 0L
                val rangeEnd = initial.end ?: duration
                var view = WaveformViewport(initial.position.toDouble(), initial.zoomLevel)
                val initialSpan = waveformViewportDuration(duration, view.zoomLevel)
                val left = view.position - initialSpan / 2
                val marker = if (down.position.y in 26.dp.toPx()..56.dp.toPx())
                    bookmarkMarkers(initial.bookmarks, initial.position.toDouble(), initialSpan, size.width.toFloat(), 42.dp.toPx())
                        .minByOrNull { abs(it.x - down.position.x) }?.takeIf { abs(it.x - down.position.x) <= 24.dp.toPx() }
                    else null
                val startX = (rangeStart - left) / initialSpan * size.width
                val endX = (rangeEnd - left) / initialSpan * size.width
                val radius = 24.dp.toPx()
                val target = when {
                    marker != null -> 0
                    initial.start != null && abs(down.position.x - startX) <= radius &&
                        (initial.end == null || abs(down.position.x - startX) <= abs(down.position.x - endX)) -> 1
                    initial.end != null && abs(down.position.x - endX) <= radius -> 2
                    else -> 0
                }
                var time = when (target) { 1 -> rangeStart.toDouble(); 2 -> rangeEnd.toDouble(); else -> view.position }
                var total = Offset.Zero
                var dragging = false
                var multiple = false
                var scrubbing = false
                var cancelled = false
                try {
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.isConsumed }) { cancelled = true; break }
                    if (event.changes.count { it.pressed } >= 2) {
                        if (!multiple) { onScrubStart(); scrubbing = true }
                        multiple = true
                        val centroid = event.calculateCentroid(useCurrent = false)
                        if (centroid != Offset.Unspecified) {
                            view = transformWaveformViewport(duration, view.position, view.zoomLevel,
                                event.calculateZoom(), centroid.x / size.width, event.calculatePan().x / size.width)
                            onViewport(view.position.roundToLong(), view.zoomLevel)
                        }
                        event.changes.forEach { it.consume() }
                    } else if (multiple) {
                        // Do not turn the finger remaining after a pinch into a boundary drag or tap.
                        event.changes.forEach { it.consume() }
                    } else {
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        val delta = change.positionChange()
                        total += delta
                        var drag = delta.x
                        if (!dragging) {
                            val slop = viewConfiguration.touchSlop
                            if (abs(total.x) > slop && abs(total.x) >= abs(total.y)) {
                                dragging = true
                                if (target != 0) onSelectionGestureStart() else { onScrubStart(); scrubbing = true }
                                drag = total.x - sign(total.x) * slop
                            } else if (abs(total.y) > slop) {
                                cancelled = true
                                break
                            }
                        }
                        if (dragging) {
                            change.consume()
                            time += drag * initialSpan / size.width * if (target == 0) -1 else 1
                            when (target) {
                                1 -> { time = time.coerceIn(0.0, (latest.end ?: duration) - 1.0); onStart(time.toLong()) }
                                2 -> { time = time.coerceIn((latest.start ?: 0L) + 1.0, duration.toDouble()); onEnd(time.toLong()) }
                                else -> {
                                    time = time.coerceIn(0.0, duration.toDouble())
                                    view = view.copy(position = time)
                                    onSeek(time.roundToLong())
                                }
                            }
                        }
                    }
                } while (event.changes.any { it.pressed })
                if (!cancelled && !dragging && !multiple) {
                    if (marker != null) bookmarkAction(marker.bookmark,
                        android.os.SystemClock.uptimeMillis() - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis)
                    else onTap((initial.position - initialSpan / 2 + down.position.x / size.width * initialSpan).roundToLong(), down.position.x < size.width / 2)
                }
                } finally {
                    if (dragging && target != 0) onSelectionGestureEnd()
                    if (scrubbing) onScrubEnd(view.position.roundToLong())
                }
            }
        }) {
        val left = state.position - span / 2
        val right = left + span
        fun x(time: Double) = ((time - left) / span * size.width).toFloat()
        val startX = x(selectionStart.toDouble())
        val endX = x(selectionEnd.toDouble())
        val labelWidth = paint.measureText(formatPlaybackPosition(duration, duration >= 3_600_000)) + 16.dp.toPx()
        val desiredStep = (span / (size.width / labelWidth).toInt().coerceIn(1, 6)).coerceAtLeast(1.0)
        val magnitude = 10.0.pow(floor(log10(desiredStep.coerceAtLeast(1.0))))
        val step = listOf(1.0, 2.0, 5.0, 10.0).first { it * magnitude >= desiredStep } * magnitude
        var tick = ceil(left / step) * step
        while (tick <= right) {
            if (tick >= 0 && tick <= duration) {
                val at = x(tick)
                drawLine(gridColor, Offset(at, 26.dp.toPx()), Offset(at, size.height), 1f)
                paint.textAlign = Paint.Align.CENTER
                val label = formatPlaybackPosition(tick.toLong(), duration >= 3_600_000)
                val halfLabel = (paint.measureText(label) / 2).coerceAtMost(size.width / 2)
                drawIntoCanvas { it.nativeCanvas.drawText(label,
                    at.coerceIn(halfLabel, size.width - halfLabel), 17.dp.toPx(), paint) }
            }
            tick += step
        }
        val textIndent = paint.textSize + 6.dp.toPx()
        val centerY = size.height / 2
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.withSave {
                var offset = 0.0
                for (segment in state.segments) {
                    val length = segment.durationUs / 1000.0
                    val visibleStart = maxOf(offset, left)
                    val visibleEnd = minOf(offset + length, right)
                    if (visibleStart < visibleEnd) for (voice in segment.voices()) {
                        val steps = if (voice.envelopes.isNullOrEmpty()) 1 else 24
                        for (step in 0 until steps) {
                            val from = visibleStart + (visibleEnd - visibleStart) * step / steps
                            val until = visibleStart + (visibleEnd - visibleStart) * (step + 1) / steps
                            val time = (from + until) / 2 - offset
                            val gain = voice.envelopes.orEmpty().fold(Math.pow(10.0, voice.gainDb / 20.0)) { value, curve -> value * curve.at(time) }
                            native.withClip(x(from).coerceIn(0f, size.width), 0f, x(until).coerceIn(0f, size.width), size.height) {
                                state.waveform?.draw(this, x(offset - voice.sourceStartUs / 1000.0),
                                    (state.sourceDuration / span * size.width).toFloat(), size.width, centerY,
                                    centerY - textIndent, waveformColor.toArgb(), gain.toFloat())
                            }
                        }
                    }
                    offset += length
                }
            }
        }
        if (state.shadeSelection) {
            val audioStart = x(0.0).coerceIn(0f, size.width)
            val audioEnd = x(duration.toDouble()).coerceIn(0f, size.width)
            val top = textIndent
            val height = (size.height - 2 * textIndent).coerceAtLeast(0f)
            val from = startX.coerceIn(audioStart, audioEnd)
            val until = endX.coerceIn(audioStart, audioEnd)
            drawRect(cutColor, Offset(from, top), Size((until - from).coerceAtLeast(0f), height))
        }
        state.splitPosition?.let { point ->
            val at = x(point.toDouble())
            drawLine(endColor, Offset(at, 26.dp.toPx()), Offset(at, size.height), 2.dp.toPx())
            paint.textAlign = Paint.Align.CENTER
            drawIntoCanvas { it.nativeCanvas.drawText("✂", at, size.height - 4.dp.toPx(), paint) }
        }
        drawLine(cursorColor, Offset(size.width / 2, 26.dp.toPx()), Offset(size.width / 2, size.height - 8.dp.toPx()), 2.dp.toPx())
        bookmarkPaint.textSize = 12.sp.toPx()
        bookmarkPaint.textAlign = Paint.Align.CENTER
        for (marker in bookmarkMarkers(state.bookmarks, state.position.toDouble(), span, size.width, 42.dp.toPx())) {
            val width = maxOf(24.dp.toPx(), bookmarkPaint.measureText(marker.label) + 12.dp.toPx()).coerceAtMost(size.width)
            val tagLeft = (marker.x - width / 2).coerceIn(0f, (size.width - width).coerceAtLeast(0f))
            drawLine(bookmarkColor, Offset(marker.x, 52.dp.toPx()), Offset(marker.x, size.height - 32.dp.toPx()), 1.dp.toPx())
            drawIntoCanvas {
                bookmarkPaint.color = bookmarkColor.toArgb()
                it.nativeCanvas.drawRoundRect(tagLeft, 28.dp.toPx(), tagLeft + width, 52.dp.toPx(), 4.dp.toPx(), 4.dp.toPx(), bookmarkPaint)
                bookmarkPaint.color = bookmarkLabelColor.toArgb()
                val metrics = bookmarkPaint.fontMetrics
                it.nativeCanvas.drawText(marker.label, tagLeft + width / 2,
                    40.dp.toPx() - (metrics.ascent + metrics.descent) / 2, bookmarkPaint)
            }
        }
        if (state.start != null) drawTimelineBoundary(startX, startColor, startLabel, "A")
        if (state.end != null) drawTimelineBoundary(endX, endColor, endLabel, "B")
        drawCircle(cursorColor, 5.dp.toPx(), Offset(size.width / 2, 31.dp.toPx()))
    }
}
