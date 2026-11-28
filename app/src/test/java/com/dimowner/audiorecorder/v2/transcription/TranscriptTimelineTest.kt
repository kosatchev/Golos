package com.dimowner.audiorecorder.v2.transcription

import com.dimowner.audiorecorder.v2.editing.*
import org.junit.Assert.*
import org.junit.Test

class TranscriptTimelineTest {
    private val source = SearchableTranscript("один два три", listOf(
        TranscriptWord("один", 100, 400), TranscriptWord("два", 1100, 1500), TranscriptWord("три", 2100, 2500)))

    @Test fun uneditedAndLevelOnlyTimelinesKeepOriginalWordObjectsAndFinalPoints() {
        val document = SearchableTranscript("речь", source.timedWords + TranscriptWord("конец", 3000, 3000))
        assertSame(document, document.onTimeline(listOf(AudioSegment(0, 3000))))
        assertSame(document, document.onTimeline(listOf(AudioSegment(0, 500), AudioSegment(500, 2000, gainDb = 6f), AudioSegment(2000, 3000))))
    }

    @Test fun trimRemovesWordsAndShiftsSearchResultsOntoTheWorkingTimeline() {
        val result = source.onTimeline(listOf(AudioSegment(1000, 3000)))
        assertEquals(listOf(TranscriptWord("два", 100, 500), TranscriptWord("три", 1100, 1500)), result.timedWords)
        assertTrue(result.index.find("один").isEmpty())
        val match = result.index.find("три").single()
        assertEquals(1100L, result.timedWords[match.firstWord].startMs)
        assertEquals("один два три", source.text)
        assertEquals(2100L, source.timedWords.last().startMs)
    }

    @Test fun internalDeletionKeepsOnlyAudibleWordsAndClosesTheTimeGap() {
        val result = source.onTimeline(listOf(AudioSegment(0, 1000), AudioSegment(2000, 3000)))
        assertEquals(listOf(TranscriptWord("один", 100, 400), TranscriptWord("три", 1100, 1500)), result.timedWords)
        assertTrue(result.index.find("два").isEmpty())
        assertEquals(listOf(TranscriptMatch(0, 1)), result.index.find("один три"))
    }

    @Test fun wordsCrossingCutsUseTheirRemainingActualInterval() {
        val result = source.onTimeline(listOf(AudioSegment(250, 1300)))
        assertEquals(listOf(TranscriptWord("один", 0, 150), TranscriptWord("два", 850, 1050)), result.timedWords)
    }

    @Test fun anEffectBoundaryInsideAWordDoesNotDuplicateTheWord() {
        val document = SearchableTranscript("длинное", listOf(TranscriptWord("длинное", 100, 900)))
        val segments = listOf(AudioSegment(200, 400), AudioSegment(400, 600, gainDb = 6f), AudioSegment(600, 800))
        assertEquals(listOf(TranscriptWord("длинное", 0, 600)), document.onTimeline(segments).timedWords)
    }

    @Test fun crossfadeIncludesBothSourceVoicesAtTheirActualOverlappingTimes() {
        val document = SearchableTranscript("лево право", listOf(TranscriptWord("лево", 850, 1000), TranscriptWord("право", 2000, 2150)))
        val segments = joinSegments(listOf(AudioSegment(0, 1000)), listOf(AudioSegment(2000, 3000)), JoinTransition(true, 100))
        assertEquals(1900L, segments.timelineDuration)
        assertEquals(listOf(TranscriptWord("лево", 850, 1000), TranscriptWord("право", 900, 1050)), document.onTimeline(segments).timedWords)
    }

    @Test fun fractionalSampleEditsRoundOnceAndStayInsideTheWorkingDuration() {
        val document = SearchableTranscript("слово", listOf(TranscriptWord("слово", 1, 2)))
        val segments = listOf(AudioSegment(0, 3, sourceStartUs = 500, sourceEndUs = 2500))
        assertEquals(listOf(TranscriptWord("слово", 1, 2)), document.onTimeline(segments).timedWords)
    }

    @Test fun silenceProducesNoFabricatedTextAndLegacyTextRemainsUntimed() {
        assertTrue(source.onTimeline(listOf(AudioSegment(500, 900))).labels.isEmpty())
        val legacy = SearchableTranscript("текст без меток")
        assertSame(legacy, legacy.onTimeline(listOf(AudioSegment(1000, 2000))))
        assertTrue(legacy.timedWords.isEmpty())
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun cancelledProjectionDoesNotPublishAPartiallyMappedTranscript() {
        source.onTimeline(listOf(AudioSegment(1000, 2000))) { throw kotlinx.coroutines.CancellationException() }
    }
}
