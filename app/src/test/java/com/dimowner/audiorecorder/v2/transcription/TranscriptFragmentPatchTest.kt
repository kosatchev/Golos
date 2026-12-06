package com.dimowner.audiorecorder.v2.transcription

import com.dimowner.audiorecorder.v2.editing.*
import org.junit.Assert.*
import org.junit.Test

class TranscriptFragmentPatchTest {
    private val doc = TimedTranscript(text = "Один  два\nТри.", sourceHash = "a".repeat(64), durationMs = 3000,
        engineId = "test", completedSamples = 48000,
        tokens = listOf(SpeechToken(1, "▁Один", 100, 500), SpeechToken(2, "▁два", 1000, 1600), SpeechToken(3, "▁Три.", 2400, 2800)),
        bookmarks = listOf(AudioBookmark("keep", 1500, "Описание")))

    @Test fun replacingOnlyTheSelectedWordPreservesAllOtherCharactersTokensAndBookmarks() {
        val range = TranscriptFragmentPatch.ranges(doc, listOf(AudioSegment(1200, 1400))).single()
        assertEquals(AudioSegment(1000, 1600), range)
        val replacement = listOf(SpeechToken(4, "▁новое", 1000, 1600))
        val updated = TranscriptFragmentPatch.apply(doc, listOf(TranscriptFragmentPatch.Replacement(range, replacement)))
        assertEquals("Один  новое\nТри.", updated.text)
        assertEquals(listOf(doc.tokens.first(), replacement.single(), doc.tokens.last()), updated.tokens)
        assertEquals(doc.bookmarks, updated.bookmarks)
        assertEquals(doc.sourceHash, updated.sourceHash)
        assertEquals(doc.durationMs, updated.durationMs)
        assertEquals("Один  два\nТри.", doc.text)
    }
    @Test fun punctuationOutsideTokenLabelsKeepsItsOriginalSpacing() {
        val punctuated = doc.copy(text = "Один  два,\nТри.")
        val updated = TranscriptFragmentPatch.apply(punctuated, listOf(TranscriptFragmentPatch.Replacement(
            AudioSegment(1000, 1600), listOf(SpeechToken(4, "▁новое", 1000, 1600)))))
        assertEquals("Один  новое,\nТри.", updated.text)
    }
    @Test fun contextWordsAreRemovedAsWholeTokenGroupsAndNewTimesStayInsideTheReplacement() {
        val tokens = listOf(SpeechToken(1, "▁Один", 50, 500), SpeechToken(2, "▁но", 980, 1300),
            SpeechToken(3, "вое", 1300, 1620), SpeechToken(4, "▁Три.", 2400, 2800))
        val cropped = TranscriptFragmentPatch.crop(tokens, AudioSegment(1000, 1600))
        assertEquals(listOf(tokens[1].copy(startMs = 1000), tokens[2].copy(endMs = 1600)), cropped)
    }
    @Test fun draftCutsMapToSeparateSourceRangesWithoutRecognizingTheRemovedMiddle() {
        val selected = listOf(AudioSegment(0, 700), AudioSegment(2200, 3000)).slice(200, 1200)
        val ranges = TranscriptFragmentPatch.ranges(doc, selected)
        assertEquals(listOf(AudioSegment(100, 700), AudioSegment(2200, 2800)), ranges)
    }
    @Test fun severalReplacementsPreserveOffsetsAndUntouchedTextBetweenThem() {
        val replacements = listOf(
            TranscriptFragmentPatch.Replacement(AudioSegment(100, 500), listOf(SpeechToken(4, "▁Первый", 100, 500))),
            TranscriptFragmentPatch.Replacement(AudioSegment(2400, 2800), listOf(SpeechToken(5, "▁последний!", 2400, 2800))))
        val updated = TranscriptFragmentPatch.apply(doc, replacements)
        assertEquals("Первый  два\nпоследний!", updated.text)
        assertEquals(doc.tokens[1], updated.tokens[1])
    }
    @Test fun missingSpeechCanBeInsertedIntoAPauseWithoutRemovingAdjacentWords() {
        val added = SpeechToken(4, "▁ещё", 1800, 2100)
        val updated = TranscriptFragmentPatch.apply(doc,
            listOf(TranscriptFragmentPatch.Replacement(AudioSegment(1700, 2200), listOf(added))))
        assertEquals("Один  два\nещё Три.", updated.text)
        assertTrue(updated.tokens.containsAll(doc.tokens))
    }
    @Test fun overlappingWordTimesExpandTransitivelySoBoundaryWordsAreNeverPartlyRemoved() {
        val overlapping = doc.copy(text = "А Б В", tokens = listOf(SpeechToken(1, "▁А", 100, 900),
            SpeechToken(2, "▁Б", 800, 1300), SpeechToken(3, "▁В", 2000, 2500)))
        assertEquals(listOf(AudioSegment(100, 1300)),
            TranscriptFragmentPatch.ranges(overlapping, listOf(AudioSegment(1200, 1250))))
    }
    @Test fun unalignedLegacyTextIsRejectedInsteadOfGuessingItsReplacementLocation() {
        assertThrows(IllegalArgumentException::class.java) {
            TranscriptFragmentPatch.ranges(doc.copy(tokens = emptyList()), listOf(AudioSegment(1000, 1600)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            TranscriptFragmentPatch.ranges(doc.copy(text = "Текст изменён независимо"), listOf(AudioSegment(1000, 1600)))
        }
    }
    @Test fun boundaryPunctuationUsesRecognitionWhilePreservingWhitespaceAndPairedSigns() {
        fun replace(text: String, label: String) = TranscriptFragmentPatch.apply(doc.copy(text = text),
            listOf(TranscriptFragmentPatch.Replacement(AudioSegment(1000, 1600),
                listOf(SpeechToken(4, "▁" + label, 1000, 1600))))).text
        assertEquals("Один  новое!\nТри.", replace("Один  два,\nТри.", "новое!"))
        assertEquals("Один  новое…\nТри.", replace("Один  два...\nТри.", "новое…"))
        assertEquals("Один «новое»,\nТри.", replace("Один «два»,\nТри.", "«новое»,"))
        assertEquals("Один (новое),\nТри.", replace("Один (два),\nТри.", "(новое),"))
        assertEquals("Один «новое»,\nТри.", replace("Один «два»,\nТри.", "новое"))
    }

}
