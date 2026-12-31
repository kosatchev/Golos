package com.dimowner.audiorecorder.v2.transcription

import com.google.gson.JsonParser
import kotlin.math.roundToLong

internal object TinyAsrNative {
    init { System.loadLibrary("golos_tinyasr") }
    external fun open(model: String, vad: String, threads: Int): Long
    external fun close(model: Long)
    external fun detect(weights: ByteArray, vad: ByteArray, threads: Int, samples: FloatArray, count: Int): String?
    external fun begin(model: Long, english: Boolean): Long
    external fun push(file: Long, samples: FloatArray, offset: Int, count: Int)
    external fun next(file: Long): ByteArray?
    external fun finish(file: Long)
    external fun end(file: Long)
}

/** The file API reports absolute word times in seconds, including the leading silence. */
internal class TinyAsrDecoder(private val model: Long, private val language: SpeechLanguage) {
    private val leadIn = FloatArray(8000)

    fun decode(samples: FloatArray, count: Int, cancellation: TranscriptionCancellation): List<SpeechToken> {
        require(count in 1..samples.size)
        cancellation.check()
        require(language != SpeechLanguage.AUTO)
        val file = TinyAsrNative.begin(model, language == SpeechLanguage.ENGLISH)
        try {
            val tokens = mutableListOf<SpeechToken>()
            val durationMs = count / 16L
            fun time(seconds: Double, minimum: Long) =
                ((seconds * 1000).roundToLong() - leadIn.size / 16L).coerceIn(minimum, durationMs)
            fun drain() {
                while (true) {
                    cancellation.check()
                    val data = TinyAsrNative.next(file) ?: return
                    cancellation.check()
                    for (element in JsonParser.parseString(data.decodeToString()).asJsonArray) {
                        val word = element.asJsonObject
                        val start = time(word["start"].asDouble, tokens.lastOrNull()?.startMs ?: 0L)
                        val end = time(word["end"].asDouble, start)
                        // TimedTranscript appends tokens across windows and splits on a leading space.
                        val space = tokens.isEmpty() || word["join"]?.asBoolean != true
                        val text = (if (space) " " else "") + word["text"].asString
                        tokens += SpeechToken(tokens.size, text, start, end)
                    }
                }
            }

            TinyAsrNative.push(file, leadIn, 0, leadIn.size)
            for (offset in 0 until count step 16000) {
                cancellation.check()
                TinyAsrNative.push(file, samples, offset, minOf(16000, count - offset))
                drain()
            }
            cancellation.check()
            TinyAsrNative.finish(file)
            drain()
            cancellation.check()
            return tokens
        } finally {
            TinyAsrNative.end(file)
        }
    }
}
