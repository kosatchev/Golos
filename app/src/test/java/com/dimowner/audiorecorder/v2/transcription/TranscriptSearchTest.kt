package com.dimowner.audiorecorder.v2.transcription

import org.junit.Assert.*
import org.junit.Test
import com.dimowner.audiorecorder.v2.audio.PlaybackInterval

class TranscriptSearchTest {
    private fun index(vararg words: String) = TranscriptSearchIndex(words.toList())
    private val words = listOf(
        TranscriptWord("один", 100, 300),
        TranscriptWord("два", 400, 600),
        TranscriptWord("три", 700, 900),
        TranscriptWord("четыре", 1000, 1200),
        TranscriptWord("пять", 1300, 1500),
    )

    @Test fun searchFoldsCaseYoAndCanonicalUnicodeWithoutChangingWordOffsets() {
        assertEquals(listOf(TranscriptMatch(1, 1), TranscriptMatch(2, 2)),
            index("начало", "Ёлка!", "е\u0308ЛКА").find("ЕЛКА"))
        assertEquals("е и й", TranscriptSearchIndex.normalize(" Ё, И — Й! "))
    }

    @Test fun phrasesIgnorePunctuationAndWhitespaceAndMapBackToDisplayedWords() {
        assertEquals(listOf(TranscriptMatch(0, 2), TranscriptMatch(3, 4)),
            index("Привет,", "—", "мир!", "Привет", "мир.").find("  привет\n\tмир "))
        assertEquals(listOf(TranscriptMatch(0, 0)), index("по-настоящему").find("по настоящему"))
    }

    @Test fun fragmentsFindEveryOccurrenceButCountRepeatedHitsInsideOneWordOnce() {
        assertEquals(listOf(TranscriptMatch(0, 0), TranscriptMatch(2, 2)),
            index("банан", "яблоко", "ананас").find("ан"))
        assertEquals(listOf(TranscriptMatch(0, 1), TranscriptMatch(1, 2)),
            index("да", "да", "да").find("да да"))
    }

    @Test fun scopeIncludesOnlyMatchesWhoseWholeWordSpanIsInsideIt() {
        val source = index("да", "да", "да", "да")
        assertEquals(listOf(TranscriptMatch(1, 2)), source.find("да да", 1..2))
        assertTrue(source.find("да да", 1..1).isEmpty())
        assertTrue(source.find("да", IntRange.EMPTY).isEmpty())
    }

    @Test fun emptyMissingOrPunctuationOnlyQueriesHaveNoMatches() {
        val source = index("речь")
        listOf("", " \n\t", "... —?!", "другое", "очень длинная отсутствующая фраза").forEach {
            assertTrue("Query: $it", source.find(it).isEmpty())
        }
        assertTrue(index("—", "...").find("слово").isEmpty())
        assertTrue(index().find("слово").isEmpty())
    }

    @Test fun plainTextKeepsOriginalOffsetsAndDoesNotInventTiming() {
        val source = SearchableTranscript("  Привет,\n\tмир!  ")
        assertFalse(source.timed)
        assertTrue(source.timedWords.isEmpty())
        val match = source.index.find("привет мир").single()
        val range = source.plainRanges[match.firstWord].first..source.plainRanges[match.lastWord].last
        assertEquals("Привет,\n\tмир!", source.text.substring(range))
    }

    @Test fun timedSearchUsesDisplayedWordGroupingEvenIfFullTextDiffers() {
        val source = SearchableTranscript("другая пунктуация", words)
        assertTrue(source.timed)
        assertTrue(source.plainRanges.isEmpty())
        assertEquals(listOf(TranscriptMatch(1, 2)), source.index.find("два три"))
    }

    @Test fun tapsBeforeAndAfterTheCurrentWordEditOnlyTheRespectiveBoundary() {
        val range = PlaybackInterval("file.wav", 2000, 100, 1500)
        assertEquals(400L to 1500L, transcriptBoundaryAtWord(words, 1, 800, range))
        assertEquals(100L to 1200L, transcriptBoundaryAtWord(words, 3, 800, range))
        // The same rule expands or contracts, regardless of distance to an old edge.
        val narrowed = range.copy(a = 400, b = 1200)
        assertEquals(100L to 1200L, transcriptBoundaryAtWord(words, 0, 800, narrowed))
        assertEquals(400L to 1500L, transcriptBoundaryAtWord(words, 4, 800, narrowed))
    }

    @Test fun currentWordIsUnchangedAndCrossedBoundariesMoveTheValidEdge() {
        val range = PlaybackInterval("file.wav", 2000, 100, 1500)
        assertNull(transcriptBoundaryAtWord(words, 2, 800, range))
        assertEquals(100L to 600L, transcriptBoundaryAtWord(words, 1, 800, range.copy(b = 300)))
        assertEquals(1000L to 1500L, transcriptBoundaryAtWord(words, 3, 800, range.copy(a = 1300)))
        assertNull(transcriptBoundaryAtWord(words, 100, 800, range))
    }

    @Test fun silenceStillUsesThePlaybackTimeAsThePivot() {
        val range = PlaybackInterval("file.wav", 2000, 100, 1500)
        assertEquals(400L to 1500L, transcriptBoundaryAtWord(words, 1, 650, range))
        assertEquals(100L to 900L, transcriptBoundaryAtWord(words, 2, 650, range))
        assertEquals(400L to 1500L, transcriptBoundaryAtWord(words, 1, 800, range.copy(a = 1000)))
    }

    @Test fun boundsIncludeOverlappingWordEndsAndRejectUnavailableOrZeroLengthSpans() {
        val overlapping = listOf(TranscriptWord("один", 100, 500), TranscriptWord("два", 200, 300))
        assertEquals(100L to 500L, TranscriptWordSelection(0, 1).bounds(overlapping))
        assertNull(TranscriptWordSelection(1).bounds(listOf(TranscriptWord("один", 0, 10))))
        assertNull(TranscriptWordSelection(0).bounds(listOf(TranscriptWord("ноль", 10, 10))))
    }

    @Test fun abScopeFollowsDisplayedWordOverlapAndExcludesBoundaryOnlyTouches() {
        assertEquals(listOf(1, 2, 3), words.indices.filter { transcriptWordScope(words, 500, 1100).includes(it) })
        assertEquals(listOf(1, 2), words.indices.filter { transcriptWordScope(words, 300, 1000).includes(it) })
        assertTrue(transcriptWordScope(words, 301, 399).isEmpty())
        assertTrue(transcriptWordScope(emptyList(), 0, 100).isEmpty())
    }

    @Test fun timedScopeExcludesNestedOutsideWordsAndPhrasesCrossingThem() {
        val overlap = listOf(TranscriptWord("длинное", 0, 4000), TranscriptWord("лишнее", 1000, 2000),
            TranscriptWord("нужное", 3000, 5000))
        val scope = transcriptWordScope(overlap, 2500, 3500)
        val index = TranscriptSearchIndex(overlap.map { it.text })
        assertTrue(index.find("лишнее", scope).isEmpty())
        assertTrue(index.find("длинное лишнее нужное", scope).isEmpty())
        assertEquals(listOf(TranscriptMatch(0, 0)), index.find("длинное", scope))
        assertEquals(listOf(TranscriptMatch(2, 2)), index.find("нужное", scope))
    }
}
