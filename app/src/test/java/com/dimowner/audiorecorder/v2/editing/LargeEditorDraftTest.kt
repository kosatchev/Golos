package com.dimowner.audiorecorder.v2.editing

import com.dimowner.audiorecorder.v2.app.editor.EditorDraft
import com.dimowner.audiorecorder.v2.app.editor.EditorSelection
import com.google.gson.Gson
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

internal fun largeEditorDraft(): EditorDraft {
    var draft = EditorDraft(EditorSelection(600_000))
    repeat(100) { index ->
        val start = 1000L + index * 4000L
        draft = draft.select(EditorSelection(draft.selection.duration, start, start + 100))
            .deleteSelection(JoinTransition(true, 10))
    }
    repeat(7) { draft = draft.select(EditorSelection(draft.selection.duration)).level(LevelChange(0.1f)) }
    return draft
}

class LargeEditorDraftTest {
    @Test fun longEditingSessionRoundTripsThroughCompactAndLegacyPlans() {
        val draft = largeEditorDraft()
        val legacy = Gson().toJson(draft.segments)
        assertTrue(legacy.length > 256 * 1024)
        assertTrue(draft.canSave)
        assertTrue(draft.encodedSegments.length < 32 * 1024)
        assertEquals(draft.segments, AudioSegments.decode(draft.encodedSegments, draft.originalDuration))
        assertEquals(draft.segments, AudioSegments.decode(legacy, draft.originalDuration))
    }

    @Test fun anUnpersistablePlanIsRejectedBeforeItBecomesAnEditorDraft() {
        val random = Random(17)
        val segments = List(2048) { index ->
            AudioSegment(index * 10L, index * 10L + 10, envelopes = List(3) {
                GainEnvelope(List(8) { point -> GainPoint(point + random.nextDouble() / 2, random.nextDouble() * 1000) })
            })
        }.validateSegments(20_480)
        assertThrows(IllegalArgumentException::class.java) { EditorDraft(EditorSelection(20_480), segments = segments) }
    }

    @Test fun compressedPlansCannotExpandWithoutABound() {
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { gzip -> repeat(8193) { gzip.write(ByteArray(1024) { ' '.code.toByte() }) } }
        val encoded = "golos-segments-gzip-v1:" + Base64.getEncoder().encodeToString(output.toByteArray())
        assertThrows(IllegalArgumentException::class.java) { AudioSegments.decode(encoded, 1000) }
    }
}
