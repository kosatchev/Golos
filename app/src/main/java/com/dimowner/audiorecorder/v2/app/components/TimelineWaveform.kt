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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.dimowner.audiorecorder.v2.transcription.numberedOrder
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
    val bookmarks: List<AudioBookmark> = emptyList(), val recordKey: String = "",
)

@Composable
internal fun TimelineWaveform(state: TimelineWaveformState, enabled: Boolean, height: Dp,
    onSeek: (Long) -> Unit, onStart: (Long) -> Unit, onEnd: (Long) -> Unit,
    onViewport: (Long, Float) -> Unit,
    onSelectionGestureStart: () -> Unit = {}, onSelectionGestureEnd: () -> Unit = {}, onScrubStart: () -> Unit = {}, onScrubEnd: (Long) -> Unit = {}, onTap: (Long, Boolean) -> Unit = { time, _ -> onSeek(time) },
    onBookmark: (AudioBookmark?, Boolean) -> Unit = { _, _ -> },
    onBookmarkMove: (AudioBookmark, Long, () -> Unit) -> Unit = { _, _, finished -> finished() }, onBookmarkDragStart: () -> Unit = {},
    onBookmarkGroup: (List<AudioBookmark>) -> Unit = {}, focusedBookmarkId: String? = null) {
    val duration = state.duration
    val selectionStart = state.start ?: 0L
    val selectionEnd = state.end ?: duration
    val latest by rememberUpdatedState(state)
    val bookmarkAction by rememberUpdatedState(onBookmark)
    val moveBookmark by rememberUpdatedState(onBookmarkMove)
    val bookmarkDragStart by rememberUpdatedState(onBookmarkDragStart)
    val bookmarkGroup by rememberUpdatedState(onBookmarkGroup)
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var preview by remember(state.recordKey, duration, state.segments) { mutableStateOf<AudioBookmark?>(null) }
    var awaitingWrite by remember(state.recordKey, duration, state.segments) { mutableStateOf(false) }
    var snappedPreview by remember(state.recordKey, duration, state.segments) { mutableStateOf(false) }
    val ordered = remember(state.bookmarks) { state.bookmarks.numberedOrder() }
    val span = waveformViewportDuration(duration, state.zoomLevel)
    val waveformColor = MaterialTheme.colorScheme.primary
    val startColor = MaterialTheme.colorScheme.primary
    val endColor = MaterialTheme.colorScheme.tertiary
    val startLabel = MaterialTheme.colorScheme.onPrimary
    val endLabel = MaterialTheme.colorScheme.onTertiary
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridColor = MaterialTheme.colorScheme.secondary
    val bookmarkPalette = bookmarkColors()
    val bookmarkLabelColor = if (bookmarkPalette.first().red < 0.6f) Color.White else Color(0xFF172023)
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
    bookmarkPaint.textSize = with(density) { 12.sp.toPx() }
    val handlePaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    handlePaint.textSize = with(density) { 12.sp.toPx() }
    val handleWidth = with(density) { maxOf(24.dp.toPx(), handlePaint.measureText("A") + 8.dp.toPx()) }
    val handleHeight = with(density) { maxOf(20.dp.toPx(), handlePaint.fontMetrics.descent - handlePaint.fontMetrics.ascent + 4.dp.toPx()) }
    val focus = preview?.id ?: focusedBookmarkId
    val baseMarkers = remember(ordered, state.position, span, canvasSize, density, focus) {
        bookmarkMarkers(ordered, state.position.toDouble(), span, canvasSize.width.toFloat(), with(density) { 42.dp.toPx() },
            sorted = true, focusedId = focus)
    }
    val handles = remember(baseMarkers, preview, state.position, span, canvasSize, density, state.start, state.end, handleWidth, handleHeight) {
        val w = canvasSize.width.toFloat(); val h = canvasSize.height.toFloat()
        val left = state.position - span / 2
        val markers = baseMarkers.mapNotNull { marker ->
            val pending = preview
            if (pending == null || marker.bookmark?.id != pending.id) marker else {
                val x = ((pending.timeMs - left) / span * w).toFloat()
                if (x in 0f..w) BookmarkMarker(x, listOf(pending), marker.label) else null
            }
        }
        markerHandles(markers, w, h, density.density,
            state.start?.let { ((it - left) / span * w).toFloat() },
            state.end?.let { ((it - left) / span * w).toFloat() }, handleWidth, handleHeight) { bookmarkPaint.measureText(it) }
    }
    val latestHandles by rememberUpdatedState(handles)
    Canvas(Modifier.fillMaxWidth().height(height).clipToBounds().onSizeChanged { canvasSize = it }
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
        .pointerInput(enabled, duration, state.recordKey, state.segments, canvasSize, awaitingWrite) {
            if (!enabled || awaitingWrite || size.width <= 0) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown()
                val initial = latest
                val handle = markerAt(latestHandles, down.position.x, down.position.y)
                val originalBookmark = handle?.bookmark?.bookmark
                var view = WaveformViewport(initial.position.toDouble(), initial.zoomLevel)
                val initialSpan = waveformViewportDuration(duration, view.zoomLevel)
                val target = when (handle?.kind) {
                    MarkerKind.START -> 1; MarkerKind.END -> 2
                    MarkerKind.BOOKMARK -> if (originalBookmark != null) 3 else 4
                    null -> 0
                }
                var time = when (target) { 1 -> initial.start!!.toDouble(); 2 -> initial.end!!.toDouble()
                    3 -> originalBookmark!!.timeMs.toDouble(); else -> view.position }
                val snap = BookmarkSnap(initial.position, initialSpan / size.width, density.density)
                var total = Offset.Zero
                var dragging = false; var multiple = false; var scrubbing = false
                var cancelled = false; var completed = false
                var releasedAt = down.uptimeMillis
                fun restoreBoundary() {
                    if (latest.recordKey == initial.recordKey && latest.segments == initial.segments) {
                        if (target == 1) onStart(initial.start!!)
                        if (target == 2) onEnd(initial.end!!)
                    }
                }
                try {
                    do {
                        val event = awaitPointerEvent()
                        releasedAt = event.changes.firstOrNull { it.id == down.id }?.uptimeMillis ?: releasedAt
                        if (event.changes.any { it.isConsumed }) { cancelled = true; break }
                        if (event.changes.count { it.pressed } >= 2) {
                            if (!multiple) {
                                if (dragging && target in 1..2) restoreBoundary()
                                preview = null; cancelled = true
                                if (!scrubbing) { onScrubStart(); scrubbing = true }
                            }
                            multiple = true
                            val centroid = event.calculateCentroid(useCurrent = false)
                            if (centroid != Offset.Unspecified) {
                                view = transformWaveformViewport(duration, view.position, view.zoomLevel,
                                    event.calculateZoom(), centroid.x / size.width, event.calculatePan().x / size.width)
                                onViewport(view.position.roundToLong(), view.zoomLevel)
                            }
                            event.changes.forEach { it.consume() }
                        } else if (multiple) event.changes.forEach { it.consume() }
                        else {
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val delta = change.positionChange(); total += delta
                            var drag = delta.x
                            if (!dragging) {
                                val slop = viewConfiguration.touchSlop
                                if (abs(total.x) > slop && abs(total.x) >= abs(total.y)) {
                                    dragging = true
                                    when (target) {
                                        1, 2 -> onSelectionGestureStart()
                                        3 -> bookmarkDragStart()
                                        0 -> { onScrubStart(); scrubbing = true }
                                    }
                                    drag = total.x - sign(total.x) * slop
                                } else if (abs(total.y) > slop) { cancelled = true; break }
                            }
                            if (dragging) {
                                change.consume()
                                time += drag * initialSpan / size.width * if (target == 0) -1 else 1
                                when (target) {
                                    1 -> { time = time.coerceIn(0.0, (latest.end ?: duration) - 1.0); onStart(time.toLong()) }
                                    2 -> { time = time.coerceIn((latest.start ?: 0L) + 1.0, duration.toDouble()); onEnd(time.toLong()) }
                                    3 -> {
                                        time = time.coerceIn(0.0, duration.toDouble())
                                        preview = originalBookmark!!.copy(timeMs = snap.at(time).coerceIn(0, duration))
                                        snappedPreview = snap.snapped
                                    }
                                    0 -> {
                                        time = time.coerceIn(0.0, duration.toDouble()); view = view.copy(position = time)
                                        onSeek(time.roundToLong())
                                    }
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (!cancelled && !multiple) {
                        if (dragging && target == 3) preview?.let {
                            completed = true; awaitingWrite = true
                            moveBookmark(originalBookmark!!, it.timeMs) { preview = null; awaitingWrite = false; snappedPreview = false }
                        }
                        else if (target == 4) {
                            if (dragging || releasedAt - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis)
                                bookmarkGroup(handle!!.bookmark!!.bookmarks)
                        }
                        else if (!dragging) {
                            if (originalBookmark != null) {
                                if (releasedAt - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis)
                                    bookmarkAction(originalBookmark, false)
                            } else if (handle == null) onTap((initial.position - initialSpan / 2 + down.position.x / size.width * initialSpan).roundToLong(), down.position.x < size.width / 2)
                        }
                        completed = true
                    }
                } finally {
                    if (!completed || target != 3) { preview = null; snappedPreview = false }
                    if (dragging && target in 1..2) {
                        if (!completed && !multiple) restoreBoundary()
                        onSelectionGestureEnd()
                    }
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
        for (handle in handles.filter { it.kind == MarkerKind.BOOKMARK }) {
            val marker = handle.bookmark!!
            val rect = handle.rect
            val color = bookmarkPalette[bookmarkColorKey(marker.bookmarks.first().id)]
            // Only tags are grouped. Each member keeps its own time and color on the waveform.
            for (bookmark in marker.bookmarks) {
                val at = x(bookmark.timeMs.toDouble())
                val lineColor = bookmarkPalette[bookmarkColorKey(bookmark.id)]
                drawLine(lineColor.copy(alpha = 0.65f), Offset(at, rect.bottom),
                    Offset(at, size.height - 32.dp.toPx()), 1.dp.toPx())
            }
            drawBookmarkFlag(rect.left, rect.top, rect.right - rect.left, rect.bottom - rect.top, color)
            if (snappedPreview && preview?.id == marker.bookmark?.id)
                drawRoundRect(color.copy(alpha = 0.25f), Offset(rect.left - 2.dp.toPx(), rect.top - 2.dp.toPx()),
                    Size(rect.right - rect.left + 4.dp.toPx(), rect.bottom - rect.top + 4.dp.toPx()), androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
            drawIntoCanvas {
                bookmarkPaint.color = bookmarkLabelColor.toArgb()
                val metrics = bookmarkPaint.fontMetrics
                it.nativeCanvas.drawText(marker.label, (rect.left + rect.right) / 2,
                    (rect.top + rect.bottom) / 2 - (metrics.ascent + metrics.descent) / 2, bookmarkPaint)
            }
        }

        handles.firstOrNull { it.kind == MarkerKind.START }?.let { drawTimelineBoundary(startX, startColor, startLabel, "A", it.rect) }
        handles.firstOrNull { it.kind == MarkerKind.END }?.let { drawTimelineBoundary(endX, endColor, endLabel, "B", it.rect) }
        drawCircle(cursorColor, 5.dp.toPx(), Offset(size.width / 2, 31.dp.toPx()))
    }
}
