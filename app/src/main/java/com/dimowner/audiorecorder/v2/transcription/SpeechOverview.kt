package com.dimowner.audiorecorder.v2.transcription

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

internal fun Flow<Map<Long, TranscriptStatus>>.recordStatus(id: Long): Flow<TranscriptStatus?> =
    map { it[id] }.distinctUntilChanged()

data class SpeechOverview(val progress: Float? = null, val preparing: Boolean = false,
    val active: Boolean = false, val showDiagnostics: Boolean = false)

fun speechOverview(rows: Collection<TranscriptStatus>): SpeechOverview {
    val progress = aggregateProgress(rows)
    return SpeechOverview(progress, progress == 0f && rows.filter { it.active }.all { it.phase.endsWith("preparing") },
        rows.any { it.active }, rows.any { it.active || it.error.isNotEmpty() })
}
