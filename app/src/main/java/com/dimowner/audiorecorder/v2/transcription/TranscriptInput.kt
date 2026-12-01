package com.dimowner.audiorecorder.v2.transcription

import java.io.FilterInputStream
import java.io.FilterReader
import java.io.IOException
import java.io.InputStream
import java.io.Reader

internal class TranscriptInputTooLarge : IOException("Transcript file exceeds its size limit")

/** Bound both allocation and provider reads; never truncate or change the original document. */
internal object TranscriptInput {
    const val MAX_BYTES = 64L * 1024 * 1024

    fun checkSize(size: Long) { if (size > MAX_BYTES) throw TranscriptInputTooLarge() }

    /** Reject oversized JSON strings before JsonReader builds them, including escaped text. */
    fun json(reader: Reader): Reader = object : FilterReader(reader) {
        private var quoted = false
        private var escaped = false
        private var unicodeDigits = 0
        private var characters = 0
        private fun accept(char: Char) {
            if (!quoted) {
                if (char == '"') { quoted = true; characters = 0 }
                return
            }
            if (unicodeDigits > 0) { unicodeDigits--; return }
            if (escaped) {
                escaped = false
                if (char == 'u') unicodeDigits = 4
                characters++
            } else when (char) {
                '"' -> { quoted = false; return }
                '\\' -> { escaped = true; return }
                else -> characters++
            }
            if (characters > TimedTranscript.MAX_TEXT_CHARACTERS) throw TranscriptInputTooLarge()
        }
        override fun read(): Int = super.read().also { if (it >= 0) accept(it.toChar()) }
        override fun read(buffer: CharArray, offset: Int, length: Int): Int =
            super.read(buffer, offset, length).also { count ->
                for (index in offset until offset + count.coerceAtLeast(0)) accept(buffer[index])
            }
    }

    fun reader(input: InputStream, size: Long = -1, check: () -> Unit = {}): Reader {
        if (size > MAX_BYTES) {
            input.close()
            throw TranscriptInputTooLarge()
        }
        return object : FilterInputStream(input) {
            private var count = 0L
            override fun read(): Int {
                check()
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val value = super.read()
                if (value >= 0 && ++count > MAX_BYTES) throw TranscriptInputTooLarge()
                return value
            }
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                check()
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                // Read at most one byte past the limit, even if a provider understates its size.
                val allowed = minOf(length.toLong(), MAX_BYTES - count + 1).toInt()
                val n = `in`.read(bytes, offset, allowed)
                if (n > 0) { count += n; if (count > MAX_BYTES) throw TranscriptInputTooLarge() }
                return n
            }
        }.reader(Charsets.UTF_8).buffered()
    }

    fun text(input: InputStream, size: Long = -1, check: () -> Unit = {}): String =
        reader(input, size, check).use { reader ->
            val result = StringBuilder()
            val buffer = CharArray(8192)
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                if (result.length.toLong() + count > TimedTranscript.MAX_TEXT_CHARACTERS) throw TranscriptInputTooLarge()
                result.append(buffer, 0, count)
            }
            result.toString()
        }
}
