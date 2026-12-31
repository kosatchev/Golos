package com.dimowner.audiorecorder.v2.library

import androidx.core.net.toUri
import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.content.Context
import android.provider.DocumentsContract
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.audio.readDescription
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.security.MessageDigest
import com.dimowner.audiorecorder.v2.transcription.onTimeline
import com.dimowner.audiorecorder.v2.transcription.numberedOrder
import com.dimowner.audiorecorder.v2.transcription.TranscriptFiles
import com.dimowner.audiorecorder.v2.transcription.SpeechLanguage
import com.dimowner.audiorecorder.v2.transcription.SpeechOptions
import com.dimowner.audiorecorder.v2.transcription.TranscriptFileConflict
import com.dimowner.audiorecorder.v2.transcription.TranscriptFileSaveResult
import javax.inject.Inject
import javax.inject.Singleton
import com.dimowner.audiorecorder.v2.editing.AudioEditAction
import com.dimowner.audiorecorder.v2.editing.LibraryEdits
import com.dimowner.audiorecorder.v2.editing.ORIGINALS_DIRECTORY

/** Shares the repository's exact mutex; never introduces a second mutation ordering. */
internal class LibraryDocuments(private val context: Context, private val database: AppDatabase,
    private val recorderPrefs: PrefsV2, private val storage: SafStorage,
    private val transcriptFiles: TranscriptFiles, private val mutex: Mutex, private val publish: () -> Unit) {
    private val dao get() = database.libraryDao()
    private val records get() = database.recordDao()
    suspend fun deleteTranscript(id: Long) = mutex.withLock {
        val bookmarks = database.bookmarkDao().get(id).map { it.bookmark() }
        if (database.transcriptDao().get(id) == null && bookmarks.isEmpty()) return@withLock
        // An empty canonical document suppresses legacy TXT discovery across scans and restarts.
        transcriptFiles.updateBookmarks(id, bookmarks, clearText = true)
        File(context.cacheDir, "transcript-share/$id").deleteRecursively()
        publish()
    }

    fun readTranscript(id: Long): String = transcriptFiles.read(id)
    fun readTimedTranscript(id: Long): com.dimowner.audiorecorder.v2.transcription.TimedTranscript? = transcriptFiles.readTimed(id)
    suspend fun discoverTranscriptFile(id: Long): Boolean = mutex.withLock { discoverTranscriptFileLocked(id) }
    private fun discoverTranscriptFileLocked(id: Long): Boolean {
        if (database.transcriptDao().get(id) != null) return false
        val record = records.getRecordById(id) ?: return false
        return try {
            if (isDocumentPath(record.path)) {
                val entry = dao.get(id) ?: return false
                if (entry.state != LibraryEntry.READY) return false
                transcriptFiles.discover(id, storage.stat(record.path).name, storage.children(entry.folderUri))
            } else {
                val audio = File(record.path)
                val sidecars = listOf(audio.nameWithoutExtension + ".txt", audio.nameWithoutExtension +
                    com.dimowner.audiorecorder.v2.transcription.TimedTranscript.LEGACY_EXTENSION,
                    com.dimowner.audiorecorder.v2.transcription.TimedTranscript.fileName(audio.name))
                val children = audio.parentFile?.listFiles().orEmpty()
                    .filter { it.isFile && (SafStorage.supported(it.name) || sidecars.any { name -> name.equals(it.name, true) }) }
                    .map { LibraryDocument(it.absolutePath, it.name, "", it.length(), it.lastModified()) }

                transcriptFiles.discover(id, audio.name, children)
            }
        } catch (cancel: CancellationException) { throw cancel
        } catch (error: Exception) { Timber.w(error, "Could not read a matching TXT during discovery"); false }
    }
    suspend fun saveTranscriptFile(id: Long, replaceExisting: String? = null): TranscriptFileSaveResult = mutex.withLock {
        try { transcriptFiles.ensure(id, replaceExisting); TranscriptFileSaveResult.Saved } catch (error: Exception) {
            Timber.w(error, "TXT save deferred; text retained in database")
            transcriptFiles.failed(id, error)
            if (error is TranscriptFileConflict) TranscriptFileSaveResult.Conflict(error.fileName, error.path)
            else TranscriptFileSaveResult.Failed
        }
    }

    suspend fun queueTranscript(id: Long, engineId: String, batch: Long, force: Boolean = false): Boolean = mutex.withLock {
        val record = requireNotNull(records.getRecordById(id))
        require(record.duration > 0 && !record.isMovedToRecycle && id != recorderPrefs.recordedRecordId)
        val existing = database.transcriptDao().get(id)
        if (existing?.state in listOf(com.dimowner.audiorecorder.v2.transcription.Transcript.RUNNING,
                com.dimowner.audiorecorder.v2.transcription.Transcript.QUEUED) ||
            existing?.state == com.dimowner.audiorecorder.v2.transcription.Transcript.DONE && !force) return@withLock false
        if (database.bookmarkDao().get(id).isNotEmpty()) {
            val document = requireNotNull(transcriptFiles.readDocument(id)) { "Bookmarks belong to different audio" }
            database.bookmarkDao().replace(id, document.bookmarks)
        }
        val before = existing ?: com.dimowner.audiorecorder.v2.transcription.Transcript(id)
        val language = SpeechOptions.read(context).language
        // A manual language change must not append a different decoder to an old prefix.
        val resume = !force && existing != null && existing.engineId == engineId &&
            (language == SpeechLanguage.AUTO || existing.language == language.code)
        database.runInTransaction {
        if (force) database.transcriptDao().deleteTokens(id)
        database.transcriptDao().save(before.copy(state = com.dimowner.audiorecorder.v2.transcription.Transcript.QUEUED,
            error = "", batch = batch, phase = "preparing", audioDurationMs = record.duration, engineId = engineId,
            language = if (resume) before.language else language.code,
            text = if (resume) before.text else "", progress = if (resume) before.progress else 0,
            completedSamples = if (resume) before.completedSamples else 0,
            alignmentJson = if (!force && (resume || before.state == com.dimowner.audiorecorder.v2.transcription.Transcript.DOCUMENT)) before.alignmentJson else ""))
        }
        true
    }

    suspend fun queueTranscriptFragment(source: com.dimowner.audiorecorder.v2.editing.AudioEditSource,
        selected: List<com.dimowner.audiorecorder.v2.editing.AudioSegment>, batch: Long): Boolean = mutex.withLock {
        val id = source.recordId
        val record = requireNotNull(records.getRecordById(id))
        source.checkRecord(record)
        require(id != recorderPrefs.recordedRecordId && !record.isMovedToRecycle)
        require(database.transcriptDao().header(id)?.state == com.dimowner.audiorecorder.v2.transcription.Transcript.DONE)
        val fragments = database.transcriptFragmentDao()
        if (fragments.get(id)?.state in listOf("queued", "running")) return@withLock false
        val document = requireNotNull(transcriptFiles.readTimed(id))
        source.checkHash(document.sourceHash)
        val ranges = com.dimowner.audiorecorder.v2.transcription.TranscriptFragmentPatch.ranges(document, selected)
        require(ranges.isNotEmpty())
        fragments.save(com.dimowner.audiorecorder.v2.transcription.TranscriptFragmentJob(id,
            java.util.UUID.randomUUID().toString(), source.sha256, source.added, source.duration,
            com.dimowner.audiorecorder.v2.editing.AudioSegments.encode(ranges),
            com.dimowner.audiorecorder.v2.transcription.bookmarkTextRevision(document),
            audioDurationMs = ranges.sumOf { it.end - it.start }, batch = batch))
        true
    }

    suspend fun commitTranscriptFragment(request: com.dimowner.audiorecorder.v2.transcription.TranscriptFragmentJob,
        replacements: List<com.dimowner.audiorecorder.v2.transcription.TranscriptFragmentPatch.Replacement>,
        check: () -> Unit) = mutex.withLock {
        val record = requireNotNull(records.getRecordById(request.recordId))
        require(!record.isMovedToRecycle && record.added == request.sourceAdded && record.duration == request.sourceDurationMs)
        val document = requireNotNull(transcriptFiles.readTimed(request.recordId))
        require(document.sourceHash == request.sourceHash)
        check()
        try {
            transcriptFiles.updateBookmarks(request.recordId, document.bookmarks, beforeCommit = check,
                transform = { current ->
                    require(current.sourceHash == request.sourceHash &&
                        com.dimowner.audiorecorder.v2.transcription.bookmarkTextRevision(current) == request.textRevision) {
                        "Transcript changed during fragment recognition"
                    }
                    com.dimowner.audiorecorder.v2.transcription.TranscriptFragmentPatch.apply(current, replacements, check)
                }, onCommitted = {
                    check()
                    if (database.transcriptFragmentDao().finish(request.recordId, request.requestId,
                            com.dimowner.audiorecorder.v2.transcription.Transcript.DONE, progress = 100) != 1)
                        throw CancellationException()
                })
        } catch (cancel: CancellationException) { throw cancel
        } catch (failure: Exception) {
            // The canonical Room commit owns the result even if provider publication is deferred.
            if (database.transcriptFragmentDao().get(request.recordId)?.let {
                    it.requestId == request.requestId && it.state == com.dimowner.audiorecorder.v2.transcription.Transcript.DONE } != true) throw failure
            transcriptFiles.failed(request.recordId, failure)
        }
        publish()
    }

    suspend fun reloadBookmarks(id: Long) {
        discoverTranscriptFile(id)
        mutex.withLock { transcriptFiles.reloadBookmarks(id) }
    }
    suspend fun saveBookmark(id: Long, bookmark: com.dimowner.audiorecorder.v2.transcription.AudioBookmark) = mutex.withLock {
        require(id != recorderPrefs.recordedRecordId)
        val current = database.bookmarkDao().get(id).map { it.bookmark() }
        transcriptFiles.updateBookmarks(id, current.filterNot { it.id == bookmark.id } + bookmark)
    }
    suspend fun deleteBookmark(id: Long, bookmarkId: String) = mutex.withLock {
        require(id != recorderPrefs.recordedRecordId)
        transcriptFiles.updateBookmarks(id, database.bookmarkDao().get(id).map { it.bookmark() }.filterNot { it.id == bookmarkId })
    }

    /** Read external document changes under the same lock before merging a patch. */
    private fun freshBookmarks(id: Long): List<com.dimowner.audiorecorder.v2.transcription.AudioBookmark> {
        discoverTranscriptFileLocked(id)
        transcriptFiles.reloadBookmarks(id)
        return database.bookmarkDao().get(id).map { it.bookmark() }
    }

    suspend fun readBookmarkCaptions(id: Long): com.dimowner.audiorecorder.v2.transcription.BookmarkCaptionIndex? {
        val document = mutex.withLock { transcriptFiles.readTimed(id) } ?: return null
        return document.words().takeIf { it.isNotEmpty() }?.let { com.dimowner.audiorecorder.v2.transcription.BookmarkCaptionIndex(it) }
    }

    suspend fun createBookmark(id: Long, bookmark: com.dimowner.audiorecorder.v2.transcription.AudioBookmark,
        automatic: Boolean): com.dimowner.audiorecorder.v2.transcription.BookmarkWriteResult = mutex.withLock {
        require(id != recorderPrefs.recordedRecordId)
        val current = freshBookmarks(id)
        if (current.any { it.id == bookmark.id }) throw com.dimowner.audiorecorder.v2.transcription.BookmarkChangedException()
        val comment = if (automatic && bookmark.comment.isBlank()) transcriptFiles.readTimed(id)?.words()?.let {
            com.dimowner.audiorecorder.v2.transcription.BookmarkCaptionIndex(it).caption(bookmark.timeMs)
        }.orEmpty() else bookmark.comment
        commitBookmarks(id, current, current + bookmark.copy(comment = comment), 0)
    }

    suspend fun prepareBookmarkCaptions(id: Long, ids: Set<String>, segments: List<com.dimowner.audiorecorder.v2.editing.AudioSegment>?):
        com.dimowner.audiorecorder.v2.transcription.BookmarkBatch? = mutex.withLock {
        require(id != recorderPrefs.recordedRecordId)
        val current = freshBookmarks(id)
        val document = transcriptFiles.readTimed(id) ?: return@withLock null
        val words = document.words()
        if (words.isEmpty()) return@withLock null
        val working = segments?.let { current.onTimeline(it) } ?: current
        val text = if (segments == null) words else
            com.dimowner.audiorecorder.v2.transcription.SearchableTranscript(document.text, words).onTimeline(segments).timedWords
        com.dimowner.audiorecorder.v2.transcription.automaticBookmarkBatch(current,
            com.dimowner.audiorecorder.v2.transcription.BookmarkCaptionIndex(text),
            com.dimowner.audiorecorder.v2.transcription.bookmarkTextRevision(document),
            ids.intersect(working.map { it.id }.toSet()), working.associate { it.id to it.timeMs })
    }

    suspend fun applyBookmarkBatch(id: Long, batch: com.dimowner.audiorecorder.v2.transcription.BookmarkBatch):
        com.dimowner.audiorecorder.v2.transcription.BookmarkWriteResult = mutex.withLock {
        require(id != recorderPrefs.recordedRecordId)
        val current = freshBookmarks(id)
        if (batch.textRevision != null) {
            val timed = transcriptFiles.readTimed(id)
            if (timed == null || com.dimowner.audiorecorder.v2.transcription.bookmarkTextRevision(timed) != batch.textRevision)
                throw com.dimowner.audiorecorder.v2.transcription.BookmarkChangedException()
        }
        commitBookmarks(id, current, batch.applyTo(current), batch.skipped)
    }

    private suspend fun commitBookmarks(id: Long, current: List<com.dimowner.audiorecorder.v2.transcription.AudioBookmark>,
        next: List<com.dimowner.audiorecorder.v2.transcription.AudioBookmark>, skipped: Int): com.dimowner.audiorecorder.v2.transcription.BookmarkWriteResult {
        val before = current.associateBy { it.id }; val after = next.associateBy { it.id }
        val changed = (before.keys + after.keys).count { before[it] != after[it] }
        if (changed == 0) return com.dimowner.audiorecorder.v2.transcription.BookmarkWriteResult(0, skipped)
        val task = currentCoroutineContext()
        try { transcriptFiles.updateBookmarks(id, next, beforeCommit = { task.ensureActive() }) }
        catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) {
            // Room commits before SAF publication. Preserve this applied result and its retry state.
            if (database.bookmarkDao().get(id).map { it.bookmark() } != next.numberedOrder() ||
                database.transcriptDao().get(id)?.fileError.isNullOrEmpty()) throw failure
            transcriptFiles.failed(id, failure)
            return com.dimowner.audiorecorder.v2.transcription.BookmarkWriteResult(changed, skipped, documentPending = true)
        }
        return com.dimowner.audiorecorder.v2.transcription.BookmarkWriteResult(changed, skipped)
    }

    suspend fun keepExistingTranscriptFile(id: Long, path: String): TranscriptFileSaveResult = mutex.withLock {
        try { transcriptFiles.keepExisting(id, path); TranscriptFileSaveResult.Saved } catch (error: Exception) {
            Timber.w(error, "Could not link existing TXT; current transcript retained")
            transcriptFiles.failed(id, error)
            if (error is TranscriptFileConflict) TranscriptFileSaveResult.Conflict(error.fileName, error.path)
            else TranscriptFileSaveResult.Failed
        }
    }

}
