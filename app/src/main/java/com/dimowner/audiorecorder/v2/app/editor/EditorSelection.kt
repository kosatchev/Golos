package com.dimowner.audiorecorder.v2.app.editor

import com.dimowner.audiorecorder.AppConstantsV2
import com.dimowner.audiorecorder.v2.editing.*
import kotlin.math.log2
import kotlin.math.pow

/** Selection times refer to the current working timeline. */
data class EditorSelection(val duration: Long, val a: Long? = null, val b: Long? = null) {
    init { require(duration > 0 && start >= 0 && end <= duration && start < end) }
    val start: Long get() = a ?: 0L
    val end: Long get() = b ?: duration
    val hasMarkers: Boolean get() = a != null || b != null
    val length: Long get() = end - start
    val isTrimmed: Boolean get() = start != 0L || end != duration
    fun withStart(value: Long) = copy(a = value.coerceIn(0, end - 1))
    fun withEnd(value: Long) = copy(b = value.coerceIn(start + 1, duration))
}

data class EditorDraft(
    val selection: EditorSelection,
    val action: AudioEditAction = AudioEditAction.KEEP_RANGE,
    val sourceStart: Long = 0,
    val sourceEnd: Long = selection.duration,
    val originalDuration: Long = selection.duration,
    val splitPosition: Long? = null,
    val splitNames: List<String>? = null,
    val segments: List<AudioSegment> = listOf(AudioSegment(sourceStart, sourceEnd)),
) {
    init {
        require(sourceStart >= 0 && sourceEnd <= originalDuration && sourceStart < sourceEnd)
        segments.validateSegments(originalDuration)
        require(selection.duration == segments.timelineDuration)
    }
    // Reject an unpersistable operation before it replaces the current undoable draft.
    val encodedSegments: String = AudioSegments.encode(segments)
    val isEdited get() = segments != listOf(AudioSegment(0, originalDuration))
    val canSave: Boolean get() = when (action) {
        AudioEditAction.KEEP_RANGE -> isEdited
        AudioEditAction.SPLIT -> splitPosition?.let { it in 1 until selection.duration } == true && splitNames?.size == 2
        AudioEditAction.RESTORE -> true
        else -> false
    }
    fun select(value: EditorSelection) = copy(selection = value)
    fun crop(start: Long, end: Long): EditorDraft {
        require(start >= 0 && start < end && end <= selection.duration)
        val split = splitPosition?.takeIf { it > start && it < end }?.minus(start)
        return copy(selection = EditorSelection(end - start), sourceStart = segments.slice(start, end).first().start,
            sourceEnd = segments.slice(start, end).last().end, segments = segments.slice(start, end), action = if (split != null) AudioEditAction.SPLIT else AudioEditAction.KEEP_RANGE,
            splitPosition = split, splitNames = if (split != null) splitNames else null)
    }
    fun deleteSelection(options: JoinTransition = JoinTransition(false)): EditorDraft {
        val left = if (selection.start > 0) segments.slice(0, selection.start) else emptyList()
        val right = if (selection.end < selection.duration) segments.slice(selection.end, selection.duration) else emptyList()
        require(left.isNotEmpty() || right.isNotEmpty())
        val next = joinSegments(left, right, options)
        val overlap = joinOverlapUs(left.timelineUs, right.timelineUs, options) / 1000.0
        val point = splitPosition?.let { when {
            it <= selection.start -> it
            it >= selection.end -> (it - selection.length - overlap).toLong()
            else -> null
        } }?.takeIf { it in 1 until next.timelineDuration }
        return copy(selection = EditorSelection(next.timelineDuration), segments = next,
            sourceStart = next.first().start, sourceEnd = next.last().end,
            splitPosition = point, splitNames = if (point != null) splitNames?.map { if (next.needsPcm) it.substringBeforeLast('.') + ".wav" else it } else null,
            action = if (point != null) AudioEditAction.SPLIT else AudioEditAction.KEEP_RANGE)
    }
    fun cutPauses(cuts: List<PauseRange>): EditorDraft {
        if (cuts.isEmpty()) return this
        require(cuts.all { it.start >= selection.start && it.end <= selection.end })
        val next = PauseRemoval.remove(segments, cuts)
        val duration = next.timelineDuration
        val selected = if (selection.hasMarkers) EditorSelection(duration,
            selection.a?.let { PauseRemoval.positionAfter(it, cuts).coerceAtMost(duration - 1) },
            selection.b?.let { PauseRemoval.positionAfter(it, cuts).coerceAtMost(duration) }) else EditorSelection(duration)
        val split = splitPosition?.let { PauseRemoval.positionAfter(it, cuts) }?.takeIf { it in 1 until duration }
        return copy(segments = next, selection = selected, sourceStart = next.first().start, sourceEnd = next.last().end,
            action = if (split != null) AudioEditAction.SPLIT else AudioEditAction.KEEP_RANGE,
            splitPosition = split, splitNames = if (split != null) splitNames else null)
    }
    fun amplify(db: Float): EditorDraft = level(LevelChange(db, smooth = false))
    fun level(change: LevelChange): EditorDraft = updated(segments.level(selection.start, selection.end, change))
    fun trim(options: CutTransitions): EditorDraft {
        val cropped = crop(selection.start, selection.end)
        return cropped.updated(cropped.segments.fadeEdges(options))
    }
    private fun updated(next: List<AudioSegment>): EditorDraft = copy(segments = next,
        splitNames = splitNames?.map { if (next.needsPcm) it.substringBeforeLast('.') + ".wav" else it })


}

internal data class EditorSnapshot(val draft: EditorDraft, val position: Long, val zoom: Float)

internal fun editorViewportDuration(duration: Long, zoomLevel: Float) =
    com.dimowner.audiorecorder.v2.app.components.waveformViewportDuration(duration, zoomLevel)
internal typealias EditorViewport = com.dimowner.audiorecorder.v2.app.components.WaveformViewport
internal fun editorTransformViewport(duration: Long, position: Double, zoomLevel: Float, factor: Float, anchor: Float, pan: Float) =
    com.dimowner.audiorecorder.v2.app.components.transformWaveformViewport(duration, position, zoomLevel, factor, anchor, pan)
