package com.dimowner.audiorecorder.v2.transcription

import com.dimowner.audiorecorder.v2.transcription.*
import com.dimowner.audiorecorder.v2.editing.*
import org.junit.Assert.*
import org.junit.Test

/** Regressions for valid overlapping token times and safe text replacement boundaries. */
class TranscriptSafetyTest {
    private fun overlapping() = TimedTranscript(text = "Длинное слово", sourceHash = "a".repeat(64),
        durationMs = 3000, engineId = "test", completedSamples = 48000,
        tokens = listOf(SpeechToken(1, "▁Дли", 100, 2000), SpeechToken(2, "нное", 500, 600),
            SpeechToken(3, "▁слово", 800, 900))).validated()

    @Test fun ordinaryMonotonicTokenTimesProvideAControl() {
        val doc = overlapping().copy(tokens = listOf(SpeechToken(1, "▁Дли", 100, 400),
            SpeechToken(2, "нное", 400, 600), SpeechToken(3, "▁слово", 800, 900)))
        assertEquals(600L, doc.words().first().endMs)
        assertEquals(listOf(AudioSegment(800, 900)), TranscriptFragmentPatch.ranges(doc, listOf(AudioSegment(850, 880))))
    }
    @Test fun wordEndMustCoverAllItsSubwordTokens() {
        assertEquals("Valid overlapping token times must not shorten the spoken word", 2000L, overlapping().words().first().endMs)
    }
    @Test fun pauseCutsMustNotRemoveAnEarlierTokenTail() {
        val spoken = overlapping().words().map { PauseRange(it.startMs, it.endMs) }
        val cuts = PauseRemoval.protect(listOf(PauseRange(1000, 1750)), spoken)
        assertTrue("The first token still covers 1000..1750 ms; no silence cut is safe there: $cuts", cuts.isEmpty())
    }
    @Test fun fragmentReplacementMustExpandAcrossTheWholeOverlappingWord() {
        val doc = overlapping()
        val range = TranscriptFragmentPatch.ranges(doc, listOf(AudioSegment(850, 880))).single()
        val updated = TranscriptFragmentPatch.apply(doc, listOf(TranscriptFragmentPatch.Replacement(range,
            listOf(SpeechToken(4, "▁замена", range.start, range.end)))))
        assertEquals("Plaintext and token text must remain aligned after replacement",
            TranscriptSearchIndex.normalize(updated.text),
            TranscriptSearchIndex.normalize(updated.words().joinToString(" ") { it.text }))
    }
    @Test fun recognizingExistingBoundaryPunctuationMustNotDuplicateIt() {
        val doc = TimedTranscript(text = "Один  два,\nТри.", sourceHash = "a".repeat(64), durationMs = 3000,
            engineId = "test", completedSamples = 48000,
            tokens = listOf(SpeechToken(1, "▁Один", 100, 500), SpeechToken(2, "▁два", 1000, 1600),
                SpeechToken(3, "▁Три.", 2400, 2800))).validated()
        val updated = TranscriptFragmentPatch.apply(doc, listOf(TranscriptFragmentPatch.Replacement(
            AudioSegment(1000, 1600), listOf(SpeechToken(4, "▁новое,", 1000, 1600)))))
        assertEquals("Один  новое,\nТри.", updated.text)
    }
    @Test fun activeWordReturnsToAnEarlierIntervalAfterAShorterOverlapEnds() {
        val lookup = TranscriptWordLookup(overlapping().words())
        assertEquals(-1, lookup.at(99))
        assertEquals(0, lookup.at(100))
        assertEquals(1, lookup.at(850))
        assertEquals(0, lookup.at(900))
        assertEquals(0, lookup.at(1000))
        assertEquals(-1, lookup.at(2000))
    }
    @Test fun intervalLookupHandlesNestedEqualStartAndZeroLengthWords() {
        val words = listOf(TranscriptWord("long", 100, 10000), TranscriptWord("same start", 100, 200),
            TranscriptWord("empty", 150, 150), TranscriptWord("later", 300, 800),
            TranscriptWord("nested", 400, 500))
        val lookup = TranscriptWordLookup(words)
        for (time in listOf(-1L, 0L, 100L, 150L, 199L, 200L, 400L, 500L, 799L, 800L, 9999L, 10000L)) {
            assertEquals("At $time", words.indexOfLast { it.startMs <= time && time < it.endMs }, lookup.at(time))
        }
        assertEquals(-1, TranscriptWordLookup(emptyList()).at(0))
    }
    @Test fun indexedLookupAgreesWithActiveIntervalsAcrossManyOverlaps() {
        val random = kotlin.random.Random(194)
        val words = List(1000) { i -> TranscriptWord("word $i", i * 10L, i * 10L + random.nextLong(0, 2000)) }
        val lookup = TranscriptWordLookup(words)
        repeat(3000) {
            val time = random.nextLong(-100, 13000)
            assertEquals(words.indexOfLast { it.startMs <= time && time < it.endMs }, lookup.at(time))
        }
    }

}
