package com.dimowner.audiorecorder.v2.transcription

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Collections
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class TranscriptInputTest {
    private class RepeatedAscii(private val size: Long) : InputStream() {
        var consumed = 0L
        var closed = false
        override fun read(): Int = if (consumed == size) -1 else { consumed++; 'x'.code }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val n = minOf(length.toLong(), size - consumed).toInt()
            if (n == 0) return -1
            java.util.Arrays.fill(buffer, offset, offset + n, 'x'.code.toByte())
            consumed += n
            return n
        }
        override fun close() { closed = true }
    }

    private fun document() = TimedTranscript(text = "Привет, мир 🌍", sourceHash = "a".repeat(64),
        durationMs = 1000, engineId = "test", completedSamples = 16000,
        tokens = listOf(SpeechToken(1, "▁Привет", 100, 200)))

    @Test fun anAdvertisedOversizedInputIsClosedWithoutReading() {
        val input = RepeatedAscii(100)
        assertThrows(TranscriptInputTooLarge::class.java) {
            TranscriptInput.reader(input, TranscriptInput.MAX_BYTES + 1)
        }
        assertEquals(0L, input.consumed)
        assertTrue(input.closed)
    }

    @Test fun utf8TextAndDocumentsRetainExactCharacters() {
        val doc = document()
        assertEquals(doc.text, TranscriptInput.text(ByteArrayInputStream(doc.text.toByteArray(Charsets.UTF_8))))
        val decoded = TranscriptInput.reader(doc.encode().byteInputStream()).use { TimedTranscript.decode(it) }
        assertEquals(doc, decoded)
    }

    private fun withUnknownField(input: InputStream) = SequenceInputStream(Collections.enumeration(listOf(
        "{\"unknown\":\"".byteInputStream(), input,
        ("\"," + document().encode().removePrefix("{")).byteInputStream(),
    )))

    @Test fun streamingJsonSkipsLargeUnknownFieldsAndAcceptsLegacyDocuments() {
        val body = RepeatedAscii(3L * 1024 * 1024)
        val actual = TranscriptInput.reader(withUnknownField(body)).use { TimedTranscript.decode(it) }
        assertEquals(document(), actual)
        assertTrue(body.closed)
        val legacy = document().copy(version = 1).encode().replace(",\"bookmarks\":[]", "")
        assertEquals(document().copy(version = 1), TimedTranscript.decode(legacy))
    }

    @Test fun aProviderCannotBypassTheReadLimitByUnderstatingItsSize() {
        val body = RepeatedAscii(TranscriptInput.MAX_BYTES + 4096)
        assertThrows(TranscriptInputTooLarge::class.java) {
            TranscriptInput.reader(withUnknownField(body), size = 1).use { TimedTranscript.decode(it) }
        }
        assertTrue(body.consumed <= TranscriptInput.MAX_BYTES + 1)
        assertTrue(body.closed)
    }

    @Test fun plainTextStopsAtItsCharacterLimitWithoutReadingTheRest() {
        val body = RepeatedAscii(TranscriptInput.MAX_BYTES * 2)
        assertThrows(TranscriptInputTooLarge::class.java) { TranscriptInput.text(body) }
        assertTrue(body.consumed <= TimedTranscript.MAX_TEXT_CHARACTERS + 2L * 8192)
        assertTrue(body.closed)
    }

    @Test fun cancellationClosesTheInputAndPropagates() {
        val body = RepeatedAscii(100_000)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            TranscriptInput.text(body, check = { if (++checks == 2) throw CancellationException("Synthetic cancel") })
        }
        assertTrue(body.consumed in 1 until 100_000)
        assertTrue(body.closed)
    }

    @Test fun streamingParsingStillRejectsMissingNullAndTrailingPayloads() {
        val json = document().encode()
        val invalid = listOf(json.replace("\"durationMs\":1000,", ""),
            json.replace("\"tokens\":[", "\"tokens\":null,\"ignored\":["),
            json.replace("\"bookmarks\":[]", "\"bookmarks\":null"), json + "{}")
        invalid.forEach { source -> assertThrows(Exception::class.java) { TimedTranscript.decode(source) } }
    }

    @Test fun theByteLimitStopsAnUnknownLengthReaderAfterAtMostOneExtraByte() {
        val input = RepeatedAscii(TranscriptInput.MAX_BYTES + 100_000)
        assertThrows(TranscriptInputTooLarge::class.java) {
            TranscriptInput.reader(input).use { reader ->
                val buffer = CharArray(8192)
                while (reader.read(buffer) >= 0) { /* Discard, keeping memory bounded. */ }
            }
        }
        assertEquals(TranscriptInput.MAX_BYTES + 1, input.consumed)
        assertTrue(input.closed)
    }

    @Test fun anOversizedJsonStringIsStoppedBeforeItsWholePayloadIsBuffered() {
        val body = RepeatedAscii(TranscriptInput.MAX_BYTES)
        assertThrows(TranscriptInputTooLarge::class.java) {
            TranscriptInput.reader(withUnknownField(body)).use { TimedTranscript.decode(it) }
        }
        assertTrue(body.consumed <= TimedTranscript.MAX_TEXT_CHARACTERS + 2L * 8192)
        assertTrue(body.closed)
    }

    @Test fun escapedQuotesBackslashesUnicodeAndSurrogatePairsRoundTrip() {
        val doc = document().copy(text = "quote: \" slash: \\ emoji: 🌍 line:\n")
        assertEquals(doc, TimedTranscript.decode(doc.encode()))
        val escaped = doc.encode().replace("🌍", "\\uD83C\\uDF0D")
        assertEquals(doc, TimedTranscript.decode(escaped))
    }

}
