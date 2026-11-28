package com.dimowner.audiorecorder.v2.app.editor

import com.dimowner.audiorecorder.v2.editing.AudioEditAction
import com.dimowner.audiorecorder.v2.editing.AudioRange
import com.dimowner.audiorecorder.v2.editing.editRanges
import org.junit.Assert.*
import org.junit.Test

class EditorSelectionTest {
    @Test fun implicitPlaybackEdgesAreNotSelectionMarkers() {
        val empty = EditorSelection(3000)
        assertFalse(empty.hasMarkers)
        assertEquals(0L, empty.start); assertEquals(3000L, empty.end)
        assertTrue(empty.withStart(0).hasMarkers)
        assertNull(empty.withStart(0).b)
        assertNull(empty.withEnd(3000).a)
        assertNotEquals(empty, EditorSelection(3000, 0, 3000))
    }

    @Test fun draggedBoundariesCannotCrossOrLeaveTheRecording() {
        val selection = EditorSelection(3000, 500, 2500)
        assertEquals(0L, selection.withStart(-10).start)
        assertEquals(2499L, selection.withStart(5000).start)
        assertEquals(501L, selection.withEnd(0).end)
        assertEquals(3000L, selection.withEnd(5000).end)
        assertEquals(2000L, selection.length)
    }

    @Test fun aDraftChangesOnlyWhenThereIsSomethingToSave() {
        val untouched = EditorDraft(EditorSelection(3000))
        assertFalse(untouched.canSave)
        val trimmed = untouched.select(EditorSelection(3000, 500, 2500))
        assertFalse(trimmed.canSave)
        assertTrue(trimmed.crop(500, 2500).canSave)
        assertEquals(AudioEditAction.KEEP_RANGE, trimmed.action)
        assertFalse(untouched.copy(action = AudioEditAction.SPLIT).canSave)
        assertTrue(untouched.copy(action = AudioEditAction.RESTORE).canSave)
    }

    @Test fun rangeEditingRemovesBothEndsInOneOperation() {
        assertEquals(listOf(AudioRange(500, 2500)), editRanges(AudioEditAction.KEEP_RANGE, 500, 3000, 2500))
        assertEquals(listOf(AudioRange(0, 2500)), editRanges(AudioEditAction.KEEP_RANGE, 0, 3000, 2500))
        assertEquals(listOf(AudioRange(500, 3000)), editRanges(AudioEditAction.KEEP_RANGE, 500, 3000, 3000))
        for ((start, end) in listOf(1000L to 1000L, 2000L to 1000L, -1L to 1000L, 0L to 3001L)) {
            assertThrows(IllegalArgumentException::class.java) { editRanges(AudioEditAction.KEEP_RANGE, start, 3000, end) }
        }
    }

    @Test fun shortRecordingsKeepNaturalDensityAndZoomHasALowerBound() {
        assertEquals(editorViewportDuration(9000, 0f), editorViewportDuration(18000, 0f), 0.01)
        assertEquals(12000.0, editorViewportDuration(9000, 0f), 0.01)
        assertEquals(120000.0, editorViewportDuration(180000, 0f), 0.01)
        assertEquals(30000.0, editorViewportDuration(180000, 2f), 0.01)
        assertEquals(100.0, editorViewportDuration(180000, 20f), 0.01)
        assertEquals(1.0, editorViewportDuration(1, 20f), 0.01)
    }

    @Test fun pinchKeepsTheAudioUnderTheFingersAndCanBeReversed() {
        val view = editorTransformViewport(180000, 60000.0, 3f, 2f, 0.75f, 0f)
        assertEquals(4f, view.zoomLevel, 0f)
        val beforeAnchor = 60000 + 0.25 * editorViewportDuration(180000, 3f)
        val afterAnchor = view.position + 0.25 * editorViewportDuration(180000, view.zoomLevel)
        assertEquals(beforeAnchor, afterAnchor, 0.001)
        val restored = editorTransformViewport(180000, view.position, view.zoomLevel, 0.5f, 0.75f, 0f)
        assertEquals(60000.0, restored.position, 0.001)
        assertEquals(3f, restored.zoomLevel, 0f)
    }

    @Test fun pinchLimitsDoNotLeaveTheUserStuckAtTheMaximumZoom() {
        val maximum = editorTransformViewport(180000, 60000.0, 0f, Float.MAX_VALUE, 0.5f, 0f)
        assertEquals(100.0, editorViewportDuration(180000, maximum.zoomLevel), 0.001)
        val wider = editorTransformViewport(180000, maximum.position, maximum.zoomLevel, 0.5f, 0.5f, 0f)
        assertEquals(200.0, editorViewportDuration(180000, wider.zoomLevel), 0.01)
        val minimum = editorTransformViewport(180000, wider.position, wider.zoomLevel, Float.MIN_VALUE, 0.5f, 0f)
        assertEquals(0f, minimum.zoomLevel, 0f)
    }

    @Test fun twoFingerPanningIsBoundedAndShortRecordingsKeepTheirNaturalScale() {
        assertEquals(0.0, editorTransformViewport(9000, 1000.0, 0f, 1f, 0.5f, 1f).position, 0.0)
        assertEquals(9000.0, editorTransformViewport(9000, 8000.0, 0f, 1f, 0.5f, -1f).position, 0.0)
        val zoomed = editorTransformViewport(9000, 4500.0, 0f, 2f, 0.5f, 0f)
        assertEquals(6000.0, editorViewportDuration(9000, zoomed.zoomLevel), 0.01)
        assertEquals(4500.0, zoomed.position, 0.0)
    }
}
