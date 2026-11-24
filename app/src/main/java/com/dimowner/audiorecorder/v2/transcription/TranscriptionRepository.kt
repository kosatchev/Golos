package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.library.LibraryMigrationPending
import com.dimowner.audiorecorder.v2.library.LibraryMigrationStatus
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TranscriptionRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: AppDatabase,
    private val library: LibraryRepository,
    private val engine: SpeechEngine,
    private val prefs: PrefsV2,
    private val migration: LibraryMigrationStatus,
    private val wakeLock: ProcessingWakeLock,
    val diagnostics: SpeechDiagnostics,
    private val decoder: PcmAudioDecoder,
) {
    private val dao get() = database.transcriptDao()
    private val tokens = ConcurrentHashMap<Long, TranscriptionCancellation>()
    private val worker = Mutex()
    private val inferenceDispatcher = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "local-speech").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val enqueueLock = Mutex()
    private val startupAttempt = java.util.concurrent.atomic.AtomicLong()
    val serviceReady = MutableStateFlow(false)
    private val _recognitionSpeed = MutableStateFlow<RecognitionSpeed?>(null)
    val recognitionSpeed: StateFlow<RecognitionSpeed?> = _recognitionSpeed.asStateFlow()
    private val observer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val statuses: StateFlow<Map<Long, TranscriptStatus>> = dao.observeStatuses().map { rows -> rows.associateBy { it.recordId } }
        .stateIn(observer, SharingStarted.Eagerly, emptyMap())

    val overview = statuses.map { speechOverview(it.values) }.distinctUntilChanged()
        .stateIn(observer, SharingStarted.Eagerly, SpeechOverview())
    fun observeStatus(id: Long): Flow<TranscriptStatus?> = statuses.recordStatus(id)
    suspend fun deleteText(id: Long) = enqueueLock.withLock {
        cancel(id)
        library.deleteTranscript(id)
    }

    suspend fun enqueue(id: Long): Boolean = enqueueLock.withLock {
        if (!migration.complete()) throw LibraryMigrationPending()
        val record = requireNotNull(database.recordDao().getRecordById(id))
        require(record.duration > 0 && !record.isMovedToRecycle && id != prefs.recordedRecordId)
        if (dao.get(id) == null) library.discoverTranscriptFile(id)
        val existing = dao.get(id)
        if (existing?.state == Transcript.DONE || existing?.state == Transcript.RUNNING || existing?.state == Transcript.QUEUED) return@withLock false
        val batch = dao.pending().firstOrNull()?.batch ?: System.currentTimeMillis()
        val model = RecognitionModel.bundled
        dao.save(if (existing != null && existing.engineId == model.id) existing.copy(
            state = Transcript.QUEUED, error = "", batch = batch, phase = "preparing", audioDurationMs = record.duration,
        ) else Transcript(id, language = "auto", batch = batch, audioDurationMs = record.duration, engineId = model.id))
        true
    }

    suspend fun cancel(id: Long) {
        tokens[id]?.let { it.cancelled.set(true); engine.cancel() }
        dao.cancel(id)
    }
    suspend fun cancelAll() {
        tokens.values.forEach { it.cancelled.set(true) }
        engine.cancel()
        dao.cancelAll()
    }
    fun interrupt() { tokens.values.forEach { it.cancelled.set(true) }; engine.cancel() }
    fun hasPending() = dao.pending().isNotEmpty()
    fun startFailed(failure: Throwable? = null) {
        diagnostics.event("foreground start failed", failure)
        dao.pending().forEach { dao.fail(it.recordId, context.getString(R.string.transcription_start_failed)) }
    }
    fun watchServiceStart() {
        val attempt = startupAttempt.incrementAndGet()
        observer.launch {
            delay(15_000)
            if (attempt == startupAttempt.get() && !serviceReady.value && hasPending()) startFailed(IllegalStateException("No foreground service acknowledgement within 15 seconds"))
        }
    }
    fun read(id: Long): String = library.readTranscript(id)
    suspend fun retryFile(id: Long, replaceExisting: String? = null) = library.saveTranscriptFile(id, replaceExisting)
    suspend fun keepExistingFile(id: Long, path: String) = library.keepExistingTranscriptFile(id, path)

    suspend fun processQueue() = withContext(inferenceDispatcher) { worker.withLock {
        try {
            dao.recover()
            while (currentCoroutineContext().isActive) {
                val next = dao.pending().firstOrNull { it.state == Transcript.QUEUED } ?: break
                if (prefs.recordedRecordId >= 0) {
                    engine.close()
                    diagnostics.event("record=${next.recordId}: waiting for recording to finish")
                }
                while (prefs.recordedRecordId >= 0 && dao.get(next.recordId)?.state == Transcript.QUEUED) delay(500)
                if (dao.get(next.recordId)?.state != Transcript.QUEUED) continue
                process(next)
            }
        } finally { engine.close() }
    } }

    private suspend fun process(request: Transcript) {
        val cancellation = TranscriptionCancellation()
        tokens[request.recordId] = cancellation
        val coroutine = currentCoroutineContext()
        val check = { coroutine.ensureActive(); cancellation.check(); wakeLock.renew() }
        val source = File(context.cacheDir, "transcription-input/${request.recordId}.audio")
        try {
            wakeLock.acquire()
            check()
            val model = RecognitionModel.bundled
            val startedAt = android.os.SystemClock.elapsedRealtime()
            diagnostics.event("record=${request.recordId}: preparing audio")
            val (record, hash) = library.prepareTranscription(request.recordId, source, check)
            diagnostics.event("record=${request.recordId}: audio ready after ${android.os.SystemClock.elapsedRealtime() - startedAt} ms; bytes=${source.length()}")
            if (dao.start(request.recordId, hash, model.id) == 0) return
            val started = dao.get(request.recordId) ?: return
            var completed = started.completedSamples
            val speedMeter = RecognitionSpeedMeter(completed, android.os.SystemClock::elapsedRealtimeNanos)
            var text = started.text
            val total = (record.duration.toDouble() * 16).toLong().coerceAtLeast(1)
            diagnostics.event("record=${request.recordId}: loading model")
            val modelAt = android.os.SystemClock.elapsedRealtime()
            val runtime = engine.open(cancellation)
            diagnostics.event("record=${request.recordId}: backend=${runtime.backend}; threads=${runtime.threads}; reused=${runtime.reused}")
            diagnostics.event("record=${request.recordId}: model ready after ${android.os.SystemClock.elapsedRealtime() - modelAt} ms; decoding audio")
            val windows = SpeechWindowBuffer(completed, model.windowSamples) { pcm, base, final ->
                check()
                val prefix = text
                speedMeter.beginChunk()
                if (_recognitionSpeed.value == null) _recognitionSpeed.value = RecognitionSpeed(request.recordId, null)
                dao.phase(request.recordId, "recognizing")
                val inferenceAt = android.os.SystemClock.elapsedRealtime()
                diagnostics.event("record=${request.recordId}: ${model.displayName} started at sample=$base, count=${pcm.size}")
                val commit: (Int, String) -> Unit = { count, recognized ->
                    require(count in 1..pcm.size) { "Invalid native checkpoint" }
                    check()
                    if (dao.get(request.recordId)?.state != Transcript.RUNNING) throw CancellationException()
                    val position = base + count
                    // A GPU fallback may replay this bounded buffer on CPU; preserve the latest committed boundary.
                    if (position > completed) {
                        val combined = listOf(prefix, recognized.trim()).filter { it.isNotBlank() }.joinToString("\n")
                        val progress = (position.toDouble() / total * 100).toInt().coerceIn(0, 99)
                        if (dao.checkpoint(request.recordId, combined, position, progress) == 0) throw CancellationException()
                        text = combined
                        completed = position
                        _recognitionSpeed.value = RecognitionSpeed(request.recordId, speedMeter.checkpoint(completed))
                        speedMeter.beginChunk()
                    }
                }
                val consumed = if (pcm.none { kotlin.math.abs(it) > 0.0001f }) {
                    commit(pcm.size, ""); pcm.size
                } else engine.transcribe(pcm, cancellation, final, commit)
                check()
                require(completed == base + consumed) { "Native engine did not commit the complete buffer" }
                diagnostics.event("record=${request.recordId}: ${model.displayName} finished buffer after ${android.os.SystemClock.elapsedRealtime() - inferenceAt} ms")
                consumed
            }
            decoder.decode(source, check) { samples, offset -> windows.accept(samples, offset) }
            check()
            windows.finish()
            check()
            diagnostics.event("record=${request.recordId}: verifying source")
            library.validateTranscriptionSource(request.recordId, hash)
            dao.phase(request.recordId, "saving")
            if (dao.complete(request.recordId, text) != 0) library.saveTranscriptFile(request.recordId)
        } catch (cancel: CancellationException) {
            dao.stop(request.recordId, Transcript.QUEUED, "")
            if (!coroutine.isActive) throw cancel
        } catch (error: Exception) {
            diagnostics.event("record=${request.recordId}: failed", error)
            timber.log.Timber.w(error, "Transcription failed for %d", request.recordId)
            dao.fail(request.recordId, context.getString(R.string.transcription_failed))
        } catch (error: LinkageError) {
            diagnostics.event("record=${request.recordId}: native library failed", error)
            dao.fail(request.recordId, context.getString(R.string.transcription_failed))
        } finally {
            _recognitionSpeed.value = null
            wakeLock.release()
            tokens.remove(request.recordId)
            source.delete()
        }
    }
}
