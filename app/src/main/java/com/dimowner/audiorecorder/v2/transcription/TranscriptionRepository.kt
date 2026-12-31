package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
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
    private val wakeLock: ProcessingWakeLock,
    val diagnostics: SpeechDiagnostics,
    private val decoder: PcmAudioDecoder,
) {
    private val dao get() = database.transcriptDao()
    private val fragments get() = database.transcriptFragmentDao()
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
    val statuses: StateFlow<Map<Long, TranscriptStatus>> = combine(dao.observeStatuses(), fragments.observe()) { rows, jobs ->
        val result = rows.associateBy { it.recordId }.toMutableMap()
        for (job in jobs) result[job.recordId]?.let { ready ->
            if (job.state in listOf(Transcript.QUEUED, Transcript.RUNNING)) result[job.recordId] = ready.copy(
                state = job.state, progress = job.progress, batch = job.batch, audioDurationMs = job.audioDurationMs,
                phase = if (job.progress == 0) "fragment_preparing" else "fragment_recognizing", error = "")
            else if (job.state == Transcript.DONE) result[job.recordId] = ready.copy(
                batch = job.batch, progress = 100, audioDurationMs = job.audioDurationMs)
            else if (job.state == Transcript.FAILED) result[job.recordId] = ready.copy(error = job.error)
        }
        result.toMap()
    }.stateIn(observer, SharingStarted.Eagerly, emptyMap())

    val overview = statuses.map { speechOverview(it.values) }.distinctUntilChanged()
        .stateIn(observer, SharingStarted.Eagerly, SpeechOverview())
    fun observeStatus(id: Long): Flow<TranscriptStatus?> = statuses.recordStatus(id)
    suspend fun deleteText(id: Long) = enqueueLock.withLock {
        cancel(id)
        library.deleteTranscript(id)
    }

    suspend fun enqueue(id: Long, force: Boolean = false): Boolean = enqueueLock.withLock {
        if (fragments.get(id)?.state in listOf(Transcript.QUEUED, Transcript.RUNNING)) return@withLock false
        val record = requireNotNull(database.recordDao().getRecordById(id))
        require(record.duration > 0 && !record.isMovedToRecycle && id != prefs.recordedRecordId)
        if (dao.header(id) == null) library.discoverTranscriptFile(id)
        val batch = (dao.pendingHeaders().map { it.batch } + fragments.pending().map { it.batch }).minOrNull() ?: System.currentTimeMillis()
        library.queueTranscript(id, RecognitionModel.bundled.id, batch, force).also { if (it) fragments.clearFinished(id) }
    }

    suspend fun enqueueFragment(source: com.dimowner.audiorecorder.v2.editing.AudioEditSource,
        selected: List<com.dimowner.audiorecorder.v2.editing.AudioSegment>): Boolean = enqueueLock.withLock {
        val batch = (dao.pendingHeaders().map { it.batch } + fragments.pending().map { it.batch }).minOrNull()
            ?: System.currentTimeMillis()
        library.queueTranscriptFragment(source, selected, batch)
    }

    suspend fun cancel(id: Long) {
        tokens[id]?.let { it.cancelled.set(true); engine.cancel() }
        fragments.cancel(id)
        dao.cancel(id)
    }
    suspend fun cancelAll() {
        tokens.values.forEach { it.cancelled.set(true) }
        engine.cancel()
        fragments.cancelAll()
        dao.cancelAll()
    }
    fun interrupt() { tokens.values.forEach { it.cancelled.set(true) }; engine.cancel() }
    fun hasPending() = dao.pendingHeaders().isNotEmpty() || fragments.pending().isNotEmpty()
    fun startFailed(failure: Throwable? = null) {
        diagnostics.event("foreground start failed", failure)
        dao.pendingHeaders().forEach { dao.fail(it.recordId, context.getString(R.string.transcription_start_failed)) }
        fragments.pending().forEach { fragments.finish(it.recordId, it.requestId, Transcript.FAILED,
            context.getString(R.string.transcription_start_failed)) }
    }
    fun watchServiceStart() {
        val attempt = startupAttempt.incrementAndGet()
        observer.launch {
            delay(15_000)
            if (attempt == startupAttempt.get() && !serviceReady.value && hasPending()) startFailed(IllegalStateException("No foreground service acknowledgement within 15 seconds"))
        }
    }
    fun observeTranscript(id: Long): Flow<Transcript?> = dao.observe(id)
    fun readTimed(id: Long): TimedTranscript? = library.readTimedTranscript(id)
    fun read(id: Long): String = library.readTranscript(id)
    suspend fun retryFile(id: Long, replaceExisting: String? = null) = library.saveTranscriptFile(id, replaceExisting)
    suspend fun keepExistingFile(id: Long, path: String) = library.keepExistingTranscriptFile(id, path)

    suspend fun processQueue() = withContext(inferenceDispatcher) { worker.withLock {
        try {
            dao.recover()
            fragments.recover()
            while (currentCoroutineContext().isActive) {
                val full = dao.pendingHeaders().firstOrNull { it.state == Transcript.QUEUED }
                val partial = fragments.pending().firstOrNull { it.state == Transcript.QUEUED }
                if (full == null && partial == null) break
                val fragment = partial?.takeIf { full == null || it.batch < full.batch }
                val id = fragment?.recordId ?: requireNotNull(full).recordId
                fun queued() = if (fragment != null) fragments.get(id)?.let {
                    it.requestId == fragment.requestId && it.state == Transcript.QUEUED } == true
                    else dao.header(id)?.state == Transcript.QUEUED
                if (prefs.recordedRecordId >= 0) {
                    engine.close()
                    diagnostics.event("record=$id: waiting for recording to finish")
                }
                while (prefs.recordedRecordId >= 0 && queued()) delay(500)
                if (!queued()) continue
                if (fragment != null) processFragment(fragment) else process(requireNotNull(full))
            }
        } finally { engine.close() }
    } }

    private suspend fun processFragment(request: TranscriptFragmentJob) {
        val cancellation = TranscriptionCancellation()
        tokens[request.recordId] = cancellation
        val coroutine = currentCoroutineContext()
        val check = {
            coroutine.ensureActive(); cancellation.check(); wakeLock.renew()
            val current = fragments.get(request.recordId)
            if (current?.requestId != request.requestId || current.state !in listOf(Transcript.QUEUED, Transcript.RUNNING))
                throw CancellationException()
        }
        val source = File(context.cacheDir, "transcription-input/fragment-${request.requestId}.audio")
        val lease = library.processing(request.recordId)
        try {
            wakeLock.acquire(); check()
            val (record, hash) = library.prepareTranscription(request.recordId, source, check)
            require(hash == request.sourceHash && record.added == request.sourceAdded && record.duration == request.sourceDurationMs)
            val original = requireNotNull(library.readTimedTranscript(request.recordId))
            require(bookmarkTextRevision(original) == request.textRevision)
            if (fragments.start(request.recordId, request.requestId) != 1) return
            require(engine.supportsTimings) { "Timed recognition required" }
            val requested = SpeechOptions.read(context).language
            val language = if (requested == SpeechLanguage.AUTO && RecognitionModel.bundled.supportsLanguageChoice) {
                SpeechLanguage.fromCode(dao.header(request.recordId)?.language)
            } else requested
            engine.open(cancellation, language)
            val ranges = com.dimowner.audiorecorder.v2.editing.AudioSegments.decode(request.rangesJson, request.sourceDurationMs)
            val replacements = mutableListOf<TranscriptFragmentPatch.Replacement>()
            var completedMs = 0L
            for (range in ranges) {
                check()
                val from = (range.start - 500).coerceAtLeast(0)
                val until = (range.end + 500).coerceAtMost(record.duration)
                val aligned = mutableListOf<SpeechToken>()
                val windows = SpeechWindowBuffer(0, RecognitionModel.bundled.windowSamples) { pcm, base, final ->
                    check()
                    val silent = pcm.none { kotlin.math.abs(it) > 0.0001f }
                    val consumed = if (silent) pcm.size else engine.transcribe(pcm, cancellation, final) { count, _ ->
                        check()
                        require(count in 1..pcm.size)
                        val done = completedMs + (from + (base + count) / 16 - range.start).coerceIn(0, range.end - range.start)
                        val progress = (done * 100 / request.audioDurationMs).toInt().coerceIn(1, 99)
                        if (fragments.progress(request.recordId, request.requestId, progress) != 1) throw CancellationException()
                    }
                    require(consumed in 1..pcm.size && (!final || consumed == pcm.size))
                    if (!silent) aligned += engine.timedTokens().map { token ->
                        token.copy(startMs = (from + base / 16 + token.startMs).coerceAtMost(until),
                            endMs = (from + base / 16 + token.endMs).coerceAtMost(until))
                    }
                    consumed
                }
                var decodedSamples = 0L
                decoder.decodeRange(source, from, until, check) { samples, offset ->
                    decodedSamples += samples.size
                    windows.accept(samples, offset)
                }
                require(decodedSamples > 0) { "No audio decoded for the selected fragment" }
                windows.finish(); check()
                replacements += TranscriptFragmentPatch.Replacement(range, TranscriptFragmentPatch.crop(aligned, range))
                completedMs += range.end - range.start
            }
            check()
            library.commitTranscriptFragment(request, replacements, check)
        } catch (cancel: CancellationException) {
            fragments.finish(request.recordId, request.requestId,
                if (coroutine.isActive) Transcript.CANCELLED else Transcript.QUEUED)
            if (!coroutine.isActive) throw cancel
        } catch (error: Exception) {
            diagnostics.event("record=${request.recordId}: fragment recognition failed; original retained", error)
            fragments.finish(request.recordId, request.requestId, Transcript.FAILED, context.getString(R.string.transcription_fragment_failed))
        } catch (error: LinkageError) {
            diagnostics.event("record=${request.recordId}: fragment runtime failed", error)
            fragments.finish(request.recordId, request.requestId, Transcript.FAILED, context.getString(R.string.transcription_fragment_failed))
        } finally {
            wakeLock.release(); tokens.remove(request.recordId); source.delete(); lease.close()
        }
    }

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
            var text = started.text
            var aligned = started.alignmentJson.takeIf { it.isNotBlank() }?.let {
                TimedTranscript.decode(it).copy(tokens = dao.tokenRows(request.recordId).map { row -> row.token() })
            }
            if (aligned == null) dao.deleteTokens(request.recordId)
            if (engine.supportsTimings && completed > (aligned?.completedSamples ?: 0)) {
                // A cancelled native window may have emitted text before its token snapshot.
                // Rewind only that unfinished window, preserving the previous aligned prefix.
                completed = aligned?.completedSamples ?: 0
                text = aligned?.text.orEmpty()
                if (dao.checkpoint(request.recordId, text, completed, (completed.toDouble() / (record.duration * 16).coerceAtLeast(1) * 100).toInt()) == 0) throw CancellationException()
            }
            val alignedTokens = aligned?.tokens.orEmpty().toMutableList()
            val speedMeter = RecognitionSpeedMeter(completed, android.os.SystemClock::elapsedRealtimeNanos)
            val total = (record.duration.toDouble() * 16).toLong().coerceAtLeast(1)
            diagnostics.event("record=${request.recordId}: loading model")
            val modelAt = android.os.SystemClock.elapsedRealtime()
            val language = when {
                !model.supportsLanguageChoice || request.engineId != model.id -> SpeechLanguage.AUTO
                // Older Russian-only checkpoints did not record the language.
                started.language == "auto" && completed > 0 && text.isNotBlank() -> SpeechLanguage.RUSSIAN
                else -> SpeechLanguage.fromCode(started.language)
            }
            val runtime = engine.open(cancellation, language)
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
                    if (dao.header(request.recordId)?.state != Transcript.RUNNING) throw CancellationException()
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
                val silent = pcm.none { kotlin.math.abs(it) > 0.0001f }
                val consumed = if (silent) {
                    commit(pcm.size, ""); pcm.size
                } else engine.transcribe(pcm, cancellation, final, commit)
                check()
                require(completed == base + consumed) { "Native engine did not commit the complete buffer" }
                if (!silent) engine.timedText()?.let { finalText ->
                    text = listOf(prefix, finalText.trim()).filter { it.isNotBlank() }.joinToString("\n")
                    if (dao.checkpoint(request.recordId, text, completed, (completed.toDouble() / total * 100).toInt().coerceIn(0, 99)) == 0) throw CancellationException()
                }
                val tokenOffset = alignedTokens.size
                val newTokens = if (silent) emptyList() else engine.timedTokens().map { token ->
                    token.copy(startMs = (base / 16 + token.startMs).coerceAtMost(record.duration),
                        endMs = (base / 16 + token.endMs).coerceAtMost(record.duration))
                }
                alignedTokens += newTokens
                aligned = TimedTranscript(text = text, sourceHash = hash, durationMs = record.duration,
                    engineId = model.id, completedSamples = completed, tokens = alignedTokens.toList()).validated()
                database.runInTransaction {
                    if (dao.alignment(request.recordId, aligned!!.metadataJson(), engine.recognitionLanguage?.code) == 0)
                        throw CancellationException()
                    dao.insertTokens(newTokens.rows(request.recordId, tokenOffset))
                }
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
