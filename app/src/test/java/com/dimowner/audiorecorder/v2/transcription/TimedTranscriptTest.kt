package com.dimowner.audiorecorder.v2.transcription

import org.junit.Assert.*
import org.junit.Test

class TimedTranscriptTest {
    private fun document(tokens: List<SpeechToken>) = TimedTranscript(text = "Привет, мир!", sourceHash = "a".repeat(64),
        durationMs = 2000, engineId = "test", completedSamples = 32000, tokens = tokens)
    private val tokens = listOf(SpeechToken(1, "▁При", 120, 160), SpeechToken(2, "вет", 320, 360),
        SpeechToken(3, ",", 360, 400), SpeechToken(4, "▁мир", 1400, 1440), SpeechToken(5, "!", 1440, 1480))

    @Test fun preservesEveryTokenAndItsActualTimeThroughJsonRoundTrip() {
        val original = document(tokens)
        assertEquals(original, TimedTranscript.decode(original.encode()))
        assertEquals(1400L, TimedTranscript.decode(original.encode()).tokens[3].startMs)
    }
    @Test fun subwordPiecesFormWordsWithoutLosingPunctuationOrPauses() {
        val words = document(tokens).words()
        assertEquals(listOf(TranscriptWord("Привет,", 120, 400), TranscriptWord("мир!", 1400, 1480)), words)
        assertEquals(-1, wordAt(words, 400))
        assertEquals(-1, wordAt(words, 1000))
        assertEquals(0, wordAt(words, 200))
        assertEquals(1, wordAt(words, 1440))
        assertEquals(-1, wordAt(words, 1600))
    }
    @Test fun byteFallbackPiecesDecodeAsUtf8RatherThanVisibleTokenCodes() {
        val words = document(listOf(SpeechToken(1,"<0xD0>",0,40), SpeechToken(2,"<0xAF>",40,80))).words()
        assertEquals("Я", words.single().text)
        assertEquals(0L, words.single().startMs)
        assertEquals(80L, words.single().endMs)
    }
    @Test fun abRangeSelectsOverlappingWordsAndExcludesTheEndBoundary() {
        val word = TranscriptWord("word", 100, 400)
        assertTrue(wordOverlaps(word, 200, 300))
        assertFalse(wordOverlaps(word, 0, 100))
        assertFalse(wordOverlaps(word, 400, 500))
        assertTrue(wordOverlaps(word.copy(endMs = 100), 100, 200))
    }
    @Test fun rejectsUnknownSchemasAndTimesOutsideAudio() {
        assertThrows(IllegalArgumentException::class.java) { TimedTranscript.decode(document(tokens).copy(version=3).encode()) }
        assertThrows(IllegalArgumentException::class.java) { document(listOf(SpeechToken(1,"bad",0,2500))).validated() }
        assertThrows(IllegalArgumentException::class.java) { document(tokens.reversed()).validated() }
        assertThrows(IllegalArgumentException::class.java) { TimedTranscript.decode("{}") }
    }
}
