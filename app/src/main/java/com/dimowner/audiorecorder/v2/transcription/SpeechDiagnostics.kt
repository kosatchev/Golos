package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Records phase timings and failures, never recording names or recognized text. */
@Singleton
class SpeechDiagnostics @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.filesDir, "diagnostics/transcription.log")
    @Synchronized fun event(message: String, failure: Throwable? = null) {
        timber.log.Timber.i(failure, "Speech: %s", message)
        try {
            file.parentFile!!.mkdirs()
            if (file.length() > 256 * 1024) file.writeText(file.readText().takeLast(128 * 1024))
            file.appendText("${System.currentTimeMillis()} [${SystemClock.elapsedRealtime()}] $message" +
                (failure?.let { "\n${it.stackTraceToString()}" } ?: "") + "\n")
        } catch (_: Exception) {}
    }
    @Synchronized fun read(): String = if (file.exists()) file.readText() else "No speech processing events recorded."
}
