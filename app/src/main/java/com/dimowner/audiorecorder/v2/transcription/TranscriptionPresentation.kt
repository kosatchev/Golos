package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Read-only UI sources and user commands; implementations own I/O and job lifetime. */
interface TranscriptionPresentation {
    val overview: StateFlow<SpeechOverview>
    val error: String
    val fileReplacement: TranscriptFileReplacement?
    fun observeStatus(id: Long): Flow<TranscriptStatus?>
    fun observeTranscript(id: Long): Flow<Transcript?>
    suspend fun read(id: Long): String
    suspend fun readTimed(id: Long): TimedTranscript?
    fun start(id: Long, force: Boolean = false)
    fun startFragment(source: com.dimowner.audiorecorder.v2.editing.AudioEditSource,
        selected: List<com.dimowner.audiorecorder.v2.editing.AudioSegment>) {}
    fun deleteText(id: Long)
    fun cancel(id: Long)
    fun cancelAll()
    fun retryFile(id: Long, replaceExisting: String? = null)
    fun dismissFileReplacement()
    fun replaceFile()
    fun keepExistingFile()
    fun dismissError()
    fun exportDiagnostics(context: Context)
    fun export(context: Context, id: Long, name: String)
    fun saveText(id: Long, uri: Uri)
}
