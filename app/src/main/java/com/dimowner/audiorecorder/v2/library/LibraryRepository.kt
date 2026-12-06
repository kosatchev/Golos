package com.dimowner.audiorecorder.v2.library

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
import java.io.Closeable
import com.dimowner.audiorecorder.v2.audio.BrokenRecordRestorer
import com.dimowner.audiorecorder.v2.data.model.RecordedAudioMetadata
import com.dimowner.audiorecorder.v2.data.room.Converters
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import com.dimowner.audiorecorder.v2.transcription.TranscriptFiles
import com.dimowner.audiorecorder.v2.data.RecordFailure
import com.dimowner.audiorecorder.v2.data.RecordOperationRejected
import com.dimowner.audiorecorder.v2.data.export.ExportSnapshot
import javax.inject.Inject
import javax.inject.Singleton
import com.dimowner.audiorecorder.v2.editing.AudioEditAction
import com.dimowner.audiorecorder.v2.editing.LibraryEdits

class LibraryFolderNotEmpty : IOException()
class LibraryFolderInUse : IOException()

@Singleton
class LibraryRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: AppDatabase,
    private val recorderPrefs: PrefsV2,
) {
    private val preferences = context.getSharedPreferences("recording_library", Context.MODE_PRIVATE)
    private val dao get() = database.libraryDao()
    private val records get() = database.recordDao()
    private val storage = SafStorage(context)
    private val transcriptFiles = TranscriptFiles(context, database)
    private val edits = LibraryEdits(context, database, storage)
    private val mutex = Mutex()
    private val processing = ProcessingRecords()
    private val converters = Converters()
    private val files = AudioStorage(context, storage)
    private val scanner = LibraryScanner(database, storage, transcriptFiles, edits::pendingPaths, processing.ids)
    private val transfers = LibraryTransfers(database, storage, files, transcriptFiles, ::publish, ::errorMessage)
    private val documents = LibraryDocuments(context, database, recorderPrefs, storage, transcriptFiles, mutex, ::publish)
    private val _snapshot = MutableStateFlow(LibrarySnapshot(
        externalMode = preferences.getBoolean("external", false),
        rootUri = preferences.getString("root", "") ?: "",
        recordingFolder = preferences.getString("folder", "") ?: "",
    ))
    val snapshot = _snapshot.asStateFlow()
    private val selected = MutableStateFlow(preferences.getString("selectedFilter", null))
    val selectedFolder = selected.asStateFlow()
    private val pending = MutableStateFlow(preferences.getBoolean("pendingFilter", false))
    val pendingOnly = pending.asStateFlow()
    val hasRoots: Boolean get() = preferences.getStringSet("roots", emptySet()).orEmpty().isNotEmpty()

    fun processing(id: Long): Closeable = processing.acquire(id)

    suspend fun selectRoot(tree: String) = mutex.withLock {
        val folder = storage.rootDocument(tree)
        storage.children(folder) // Validate the grant before changing the working configuration.
        val roots = preferences.getStringSet("roots", emptySet()).orEmpty().toSet() + tree
        commitPreferences { putStringSet("roots", roots); putString("root", tree)
            putString("folder", folder); putString("folderPath", ""); putBoolean("external", true); remove("selectedFilter") }
        _snapshot.update { it.copy(externalMode = true, rootUri = tree, recordingFolder = folder, message = "") }
        selected.value = null
    }

    fun setExternalMode(enabled: Boolean) {
        if (enabled && _snapshot.value.rootUri.isBlank()) return
        commitPreferences { putBoolean("external", enabled) }
        _snapshot.update { it.copy(externalMode = enabled) }
    }

    fun selectFolder(uri: String?) {
        val folder = _snapshot.value.folders.firstOrNull { it.uri == uri }
        commitPreferences {
            putString("selectedFilter", uri); putBoolean("pendingFilter", false)
            if (folder != null) { putString("root", folder.rootUri); putString("folder", folder.uri); putString("folderPath", folder.path) }
        }
        selected.value = uri
        pending.value = false
        if (folder != null) _snapshot.update { it.copy(rootUri = folder.rootUri, recordingFolder = folder.uri) }
    }

    fun showPendingOnly(enabled: Boolean) {
        commitPreferences { remove("selectedFilter"); putBoolean("pendingFilter", enabled) }
        selected.value = null
        pending.value = enabled
    }

    fun useRecordingFolder(uri: String) {
        val folder = _snapshot.value.folders.first { it.uri == uri }
        commitPreferences { putString("root", folder.rootUri); putString("folder", folder.uri)
            putString("folderPath", folder.path); putBoolean("external", true) }
        _snapshot.update { it.copy(rootUri = folder.rootUri, recordingFolder = folder.uri, externalMode = true) }
    }

    /** Called before recording starts: later settings changes cannot redirect this recording. */
    suspend fun prepareRecording(id: Long, source: String) {
        val state = _snapshot.value
        if (!state.externalMode || state.rootUri.isEmpty()) return
        val folder = state.folders.firstOrNull { it.uri == state.recordingFolder }
        dao.save(LibraryEntry(
            recordId = id, rootUri = state.rootUri,
            folderUri = state.recordingFolder.ifEmpty { storage.rootDocument(state.rootUri) },
            folderPath = folder?.path ?: preferences.getString("folderPath", "").orEmpty(), sourcePath = source,
            targetName = transferName(File(source).name),
        ))
        publish()
    }

    /** The caller owns a complete private copy. Registration and transfer intent commit together. */
    suspend fun importAudio(file: File, metadata: AudioMetadata, destination: LibrarySnapshot, onRegistered: () -> Unit = {}): Long = mutex.withLock {
        val now = System.currentTimeMillis()
        var id = 0L
        database.runInTransaction {
            id = records.insertRecord(RecordEntity(name = file.nameWithoutExtension,
                duration = metadata.duration, created = now, added = now, removed = Long.MAX_VALUE,
                path = file.absolutePath, format = file.extension, size = file.length(),
                sampleRate = metadata.sampleRate, channelCount = metadata.channels, bitrate = metadata.bitrate,
                isBookmarked = false, isWaveformProcessed = false, isMovedToRecycle = false, amps = intArrayOf()))
            if (destination.externalMode && destination.rootUri.isNotEmpty()) {
                dao.save(LibraryEntry(recordId = id, rootUri = destination.rootUri, folderUri = "",
                    folderPath = IMPORT_DIRECTORY, sourcePath = file.absolutePath, targetName = transferName(file.name)))
            }
        }
        onRegistered()
        dao.get(id)?.let { transfer(it) }
        publish()
        id
    }

    suspend fun manages(id: Long): Boolean = dao.get(id) != null || database.transcriptDao().get(id) != null || database.editDao().origin(id) != null

    /** Resolve a queue ID after renames/edits, without loading waveforms or inferring provider paths. */
    suspend fun playbackQueueItem(id: Long): com.dimowner.audiorecorder.v2.audio.PlaybackQueueItem? = mutex.withLock {
        if (id == recorderPrefs.recordedRecordId) return@withLock null
        val record = records.getRecordMetadata(listOf(id)).singleOrNull() ?: return@withLock null
        if (record.duration <= 0) return@withLock null
        val coroutine = currentCoroutineContext()
        coroutine.ensureActive()
        val path = _snapshot.value.playbackLocation(record.path)
        val readable = try { storage.input(path).use { it.read() >= 0 } }
        catch (_: IOException) { false }
        catch (_: SecurityException) { false }
        coroutine.ensureActive()
        if (!readable) return@withLock null
        com.dimowner.audiorecorder.v2.audio.PlaybackQueueItem(record.id, path, record.name, record.duration)
    }

    /** Read the editor's row and audio identity together with respect to edits and transfers. */
    suspend fun prepareEditorSource(id: Long): Pair<RecordEntity, String>? = mutex.withLock {
        val record = records.getRecordById(id) ?: return@withLock null
        if (record.duration <= 0 || record.isMovedToRecycle || id == recorderPrefs.recordedRecordId)
            return@withLock null
        val task = currentCoroutineContext()
        record to storage.digest(_snapshot.value.playbackLocation(record.path)) { task.ensureActive() }
    }

    suspend fun editRecord(id: Long, at: Long, action: AudioEditAction,
        cancellation: com.dimowner.audiorecorder.v2.editing.EditCancellation = com.dimowner.audiorecorder.v2.editing.EditCancellation(),
        onCommit: () -> Unit = {}, end: Long? = null, splitNames: List<String>? = null, sourceStart: Long = 0, segments: String? = null, output: com.dimowner.audiorecorder.v2.editing.AudioEditOutput = com.dimowner.audiorecorder.v2.editing.AudioEditOutput.AUTO,
        expectedSource: com.dimowner.audiorecorder.v2.editing.AudioEditSource? = null): List<Long> = mutex.withLock {
        require(id != recorderPrefs.recordedRecordId)
        val lease = processing.acquire(id)
        _snapshot.update { it.copy(busy = true) }
        try {
            val coroutine = currentCoroutineContext()
            edits.apply(id, at, action, end = end, splitNames = splitNames, sourceStart = sourceStart, segments = segments, output = output,
                expectedSource = expectedSource, beforeCommit = { cancellation.commit(); onCommit() }) {
                coroutine.ensureActive(); cancellation.check()
            }
        } finally {
            lease.close()
            _snapshot.update { it.copy(busy = false) }
            publish()
        }
    }

    // A read-only snapshot must not queue behind a full directory scan. An open stream survives
    // local renames; concurrent replacements are detected by the source hash before completion.
    suspend fun prepareTranscription(id: Long, target: File, checkCancelled: () -> Unit): Pair<RecordEntity, String> {
        val record = requireNotNull(records.getRecordById(id))
        require(record.duration > 0 && !record.isMovedToRecycle && id != recorderPrefs.recordedRecordId)
        target.parentFile!!.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256")
        storage.input(_snapshot.value.playbackLocation(record.path)).use { input -> target.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkCancelled()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n); output.write(buffer, 0, n)
            }
        } }
        return record to digest.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun validateTranscriptionSource(id: Long, hash: String) {
        val record = requireNotNull(records.getRecordById(id))
        require(storage.digest(_snapshot.value.playbackLocation(record.path)) == hash) { "Audio changed during transcription" }
    }

    suspend fun deleteTranscript(id: Long) = documents.deleteTranscript(id)
    fun readTranscript(id: Long): String = documents.readTranscript(id)
    fun readTimedTranscript(id: Long) = documents.readTimedTranscript(id)
    suspend fun discoverTranscriptFile(id: Long) = documents.discoverTranscriptFile(id)
    suspend fun saveTranscriptFile(id: Long, replaceExisting: String? = null) = documents.saveTranscriptFile(id, replaceExisting)
    suspend fun queueTranscript(id: Long, engineId: String, batch: Long, force: Boolean = false) = documents.queueTranscript(id, engineId, batch, force)
    suspend fun queueTranscriptFragment(source: com.dimowner.audiorecorder.v2.editing.AudioEditSource,
        segments: List<com.dimowner.audiorecorder.v2.editing.AudioSegment>, batch: Long) = documents.queueTranscriptFragment(source, segments, batch)
    internal suspend fun commitTranscriptFragment(request: com.dimowner.audiorecorder.v2.transcription.TranscriptFragmentJob,
        replacements: List<com.dimowner.audiorecorder.v2.transcription.TranscriptFragmentPatch.Replacement>, check: () -> Unit) =
        documents.commitTranscriptFragment(request, replacements, check)

    suspend fun reloadBookmarks(id: Long) = documents.reloadBookmarks(id)
    suspend fun saveBookmark(id: Long, bookmark: com.dimowner.audiorecorder.v2.transcription.AudioBookmark) = documents.saveBookmark(id, bookmark)
    suspend fun deleteBookmark(id: Long, bookmarkId: String) = documents.deleteBookmark(id, bookmarkId)
    suspend fun readBookmarkCaptions(id: Long) = documents.readBookmarkCaptions(id)
    suspend fun createBookmark(id: Long, bookmark: com.dimowner.audiorecorder.v2.transcription.AudioBookmark, automatic: Boolean = false) = documents.createBookmark(id, bookmark, automatic)
    suspend fun prepareBookmarkCaptions(id: Long, ids: Set<String>, segments: List<com.dimowner.audiorecorder.v2.editing.AudioSegment>? = null) = documents.prepareBookmarkCaptions(id, ids, segments)
    suspend fun applyBookmarkBatch(id: Long, batch: com.dimowner.audiorecorder.v2.transcription.BookmarkBatch) = documents.applyBookmarkBatch(id, batch)
    suspend fun keepExistingTranscriptFile(id: Long, path: String) = documents.keepExistingTranscriptFile(id, path)

    suspend fun shareSources(ids: List<Long>): List<com.dimowner.audiorecorder.v2.data.export.ShareSource> = mutex.withLock {
        if (ids.isEmpty()) throw RecordOperationRejected(RecordFailure.NOT_FOUND)
        ids.distinct().map { id ->
            if (id == recorderPrefs.recordedRecordId) throw RecordOperationRejected(RecordFailure.BUSY)
            val record = records.getRecordById(id) ?: throw RecordOperationRejected(RecordFailure.NOT_FOUND)
            val path = _snapshot.value.playbackLocation(record.path)
            if (!files.exists(AudioLocation.parse(path))) throw RecordOperationRejected(RecordFailure.NOT_FOUND)
            com.dimowner.audiorecorder.v2.data.export.ShareSource(path, record.name, record.format)
        }
    }

    /** Immutable export pair prepared under the same lock as rename/edit/transfer. */
    suspend fun prepareExport(id: Long, directory: File, checkCancelled: () -> Unit = {}): ExportSnapshot = mutex.withLock {
        checkCancelled()
        if (id == recorderPrefs.recordedRecordId) throw RecordOperationRejected(RecordFailure.BUSY)
        val record = records.getRecordById(id) ?: throw RecordOperationRejected(RecordFailure.NOT_FOUND)
        val source = _snapshot.value.playbackLocation(record.path)
        val name = if (isDocumentPath(source)) storage.stat(source).name else File(source).name
        check(directory.mkdirs())
        val audio = File(directory, name.replace('/', '_').replace('\\', '_'))
        val hash = storage.digest(source, checkCancelled)
        storage.input(source).use { input -> java.io.FileOutputStream(audio).use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
            output.fd.sync()
        } }
        val text = if (database.transcriptDao().get(id)?.state == com.dimowner.audiorecorder.v2.transcription.Transcript.DONE)
            File(directory, audio.nameWithoutExtension + ".txt").apply { writeText(transcriptFiles.read(id, hash), Charsets.UTF_8) } else null
        checkCancelled()
        if (storage.digest(source, checkCancelled) != hash || storage.digest(audio.path, checkCancelled) != hash)
            throw RecordOperationRejected(RecordFailure.SOURCE_CHANGED)
        ExportSnapshot(audio, text)
    }

    /** Own the audio/document pair before background rendering; editor identity is mandatory. */
    suspend fun prepareFragment(source: com.dimowner.audiorecorder.v2.editing.AudioEditSource,
        directory: File, audio: Boolean, checkCancelled: () -> Unit): com.dimowner.audiorecorder.v2.data.export.FragmentSource = mutex.withLock {
        checkCancelled()
        if (source.recordId == recorderPrefs.recordedRecordId) throw RecordOperationRejected(RecordFailure.BUSY)
        val record = records.getRecordById(source.recordId) ?: throw RecordOperationRejected(RecordFailure.NOT_FOUND)
        source.checkRecord(record)
        if (record.isMovedToRecycle) throw RecordOperationRejected(RecordFailure.NOT_FOUND)
        val path = _snapshot.value.playbackLocation(record.path)
        source.checkHash(storage.digest(path, checkCancelled))
        val document = if (audio) null else transcriptFiles.readTimed(record.id)
        val copy = if (audio) {
            check(directory.mkdirs())
            File(directory, "source.audio").also { file ->
                storage.input(path).use { input -> file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        checkCancelled(); val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                    }
                    output.fd.sync()
                } }
                source.checkHash(storage.digest(file.path, checkCancelled))
            }
        } else null
        source.checkHash(storage.digest(path, checkCancelled))
        com.dimowner.audiorecorder.v2.data.export.FragmentSource(record.name, copy, document)
    }

    suspend fun setRecycled(ids: List<Long>, recycled: Boolean): Int = mutex.withLock {
        val rows = records.getRecordsByIds(ids).map {
            it.copy(isMovedToRecycle = recycled, removed = if (recycled) System.currentTimeMillis() else Long.MAX_VALUE)
        }
        records.updateRecords(rows)
    }

    suspend fun saveDescription(id: Long, description: String, writeToFile: Boolean): Boolean = mutex.withLock {
        val record = records.getRecordById(id) ?: return@withLock false
        // External documents retain their existing embedded metadata. Notes remain editable
        // in Room; rewriting a document in place would undermine verified transfer safety.
        if (!isDocumentPath(record.path) && (writeToFile || File(record.path).readDescription().isNotEmpty())) {
            require(id != recorderPrefs.recordedRecordId)
            val saved = edits.updateDescription(id, description, writeToFile)
            publish()
            return@withLock saved
        }
        records.updateRecord(record.copy(description = description)) == 1
    }

    suspend fun refresh() = mutex.withLock {
        _snapshot.update { it.copy(busy = true, message = "") }
        try {
            edits.recover()
            for (entry in dao.all()) {
                currentCoroutineContext().ensureActive()
                val record = records.getRecordById(entry.recordId) ?: continue
                if (record.isMovedToRecycle || record.duration <= 0 || entry.recordId == recorderPrefs.recordedRecordId ||
                    entry.recordId in processing.ids) continue
                if (entry.state != LibraryEntry.READY || entry.sourcePath.isNotEmpty()) transfer(entry)
            }
            val roots = (preferences.getStringSet("roots", emptySet()).orEmpty() + dao.all().map { it.rootUri }).sortedBy { if (it == _snapshot.value.rootUri) "" else it }
            val seenDocuments = mutableSetOf<String>()
            val folders = mutableListOf<LibraryFolder>()
            var failedRoots = 0
            for (root in roots) {
                try {
                    folders += scan(root, seenDocuments)
                } catch (cancel: CancellationException) { throw cancel
                } catch (error: Exception) {
                    Timber.w(error, "Library root unavailable")
                    failedRoots++
                    folders += _snapshot.value.folders.filter { it.rootUri == root }
                    dao.all().filter { it.rootUri == root && it.state == LibraryEntry.READY }.forEach {
                        dao.save(it.copy(available = false))
                    }
                }
            }
            _snapshot.update { it.copy(
                folders = folders,
                message = if (failedRoots > 0) context.getString(R.string.library_unavailable) else "",
            ) }
            for (transcript in database.transcriptDao().finishedHeaders()) {
                try { transcriptFiles.ensure(transcript.recordId) } catch (error: Exception) { transcriptFiles.failed(transcript.recordId, error) }
            }
        } finally {
            _snapshot.update { it.copy(busy = false) }
            publish()
        }
    }

    private suspend fun transfer(initial: LibraryEntry) = transfers.transfer(initial)
    private suspend fun scan(root: String, seenDocuments: MutableSet<String>) = scanner.scan(root, seenDocuments)

    suspend fun createFolder(parent: String, name: String) = mutex.withLock {
        require(SafStorage.validName(name))
        require(_snapshot.value.folders.any { it.uri == parent })
        require(storage.children(parent).none { it.name == name })
        storage.create(parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
    }

    suspend fun deleteEmptyFolder(uri: String) = mutex.withLock {
        val state = _snapshot.value
        val folder = state.folders.first { it.uri == uri }
        val identity = SafStorage.identity(uri)
        require(folder.depth > 0 && state.folders.none {
            it.depth == 0 && SafStorage.identity(it.uri) == identity
        }) // A library root is never a disposable category, including through another tree grant.
        val parentPath = folder.path.substringBeforeLast('/', "")
        val parent = state.folders.first { it.rootUri == folder.rootUri && it.path == parentPath }
        if (dao.all().any {
            SafStorage.identity(it.folderUri) == identity &&
                (it.state != LibraryEntry.READY || it.sourcePath.isNotEmpty())
        }) throw LibraryFolderInUse()
        require(storage.stat(uri).isDirectory)
        // Check ALL children, including unsupported and zero-byte files. Document providers
        // may delete directories recursively; an audio-only index cannot establish emptiness.
        if (storage.children(uri).isNotEmpty()) throw LibraryFolderNotEmpty()
        check(storage.delete(uri))
        val deletingRecordingFolder = SafStorage.identity(state.recordingFolder) == identity
        if (deletingRecordingFolder) {
            commitPreferences { putString("root", parent.rootUri); putString("folder", parent.uri)
                putString("folderPath", parent.path) }
        }
        if (selected.value?.let { SafStorage.identity(it) } == identity) {
            commitPreferences { putString("selectedFilter", parent.uri) }
            selected.value = parent.uri
        }
        _snapshot.update { it.copy(
            rootUri = if (deletingRecordingFolder) parent.rootUri else it.rootUri,
            recordingFolder = if (deletingRecordingFolder) parent.uri else it.recordingFolder,
            folders = it.folders.filterNot { child -> SafStorage.identity(child.uri) == identity },
        ) }
        publish()
    }

    suspend fun moveRecord(id: Long, destination: String) = moveRecords(listOf(id), destination)

    suspend fun moveRecords(ids: List<Long>, destination: String) = mutex.withLock {
        require(ids.isNotEmpty())
        val folder = _snapshot.value.folders.first { it.uri == destination }
        // Validate the whole selection before reserving any transfer. Files are copied
        // later by the existing verified-transfer service, with per-record recovery.
        val transfers = ids.distinct().mapNotNull { id ->
            val record = requireNotNull(records.getRecordById(id))
            require(!record.isMovedToRecycle && record.duration > 0 &&
                id != recorderPrefs.recordedRecordId && id !in processing.ids)
            val existing = dao.get(id)
            require(existing == null || (existing.state == LibraryEntry.READY && existing.sourcePath.isEmpty()) ||
                (existing.state == LibraryEntry.WAITING && existing.documentUri.isEmpty()))
            if (existing?.folderUri == destination) null else LibraryEntry(
                id, folder.rootUri, folder.uri, folder.path, sourcePath = record.path,
                targetName = transferName("${record.name}.${record.format}"),
            )
        }
        database.runInTransaction { transfers.forEach { dao.save(it) } }
        publish()
    }

    suspend fun renameRecord(id: Long, newName: String): Boolean = mutex.withLock {
        if (!SafStorage.validName(newName)) throw RecordOperationRejected(RecordFailure.INVALID_NAME)
        if (id == recorderPrefs.recordedRecordId) throw RecordOperationRejected(RecordFailure.BUSY)
        val renamed = edits.rename(id, newName)
        publish()
        renamed
    }

    suspend fun deleteRecord(id: Long): Boolean = mutex.withLock {
        val record = records.getRecordById(id) ?: return@withLock false
        deleteRecordLocked(record)
    }

    /** A stale lost-records screen must never forget a live or managed recording. */
    suspend fun deleteLostRecord(id: Long): Boolean = mutex.withLock {
        val record = records.getRecordById(id) ?: return@withLock false
        if (record.isMovedToRecycle || id == recorderPrefs.recordedRecordId || id in processing.ids || dao.get(id) != null)
            return@withLock false
        val source = AudioLocation.parse(record.path) as? AudioLocation.LocalFile ?: return@withLock false
        // exists() == false also covers access failures. Only proven absence permits forgetting.
        if (!java.nio.file.Files.notExists(source.file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            return@withLock false
        records.deleteRecordById(id)
        publish()
        true
    }

    /** A restore or a new recycle operation invalidates a previously selected trash entry. */
    suspend fun deleteRecycledRecord(id: Long, expectedRemoved: Long): Boolean = mutex.withLock {
        val record = records.getRecordById(id) ?: return@withLock false
        if (!record.isMovedToRecycle || record.removed != expectedRemoved || id == recorderPrefs.recordedRecordId)
            return@withLock false
        deleteRecordLocked(record)
    }

    private fun deleteRecordLocked(record: RecordEntity): Boolean {
        val id = record.id
        val entry = dao.get(id)
        val reserved = if (entry != null && entry.state != LibraryEntry.READY && entry.documentUri.isEmpty() &&
            entry.folderUri.isNotEmpty() && TransferNames.reserved(entry.targetName)) {
            storage.children(entry.folderUri).firstOrNull { it.name == entry.targetName }?.uri.orEmpty()
        } else ""
        val ownedTarget = entry?.takeIf { it.state == LibraryEntry.READY || TransferNames.reserved(it.targetName) }?.documentUri.orEmpty()
        val deleted = edits.deleteRecord(id) removeFiles@ {
            for (path in setOf(ownedTarget, reserved, record.path, entry?.sourcePath.orEmpty()).filter { it.isNotEmpty() }) {
                if (exists(path) && !deleteFile(path)) return@removeFiles false
            }
            transcriptFiles.delete(id)
            true
        }
        publish()
        return deleted
    }

    suspend fun recoverEdits() = mutex.withLock { edits.recover(); publish() }

    suspend fun restoreBrokenRecord(id: Long, restorer: BrokenRecordRestorer,
        amplitudes: IntArray?): Boolean = mutex.withLock {
        LibraryRecovery(records, restorer).restore(id, amplitudes)
    }

    suspend fun setFlag(id: Long, flagged: Boolean): Boolean = mutex.withLock {
        records.setFlag(id, flagged) == 1
    }

    suspend fun cacheDescription(id: Long, expectedPath: String, description: String): Boolean = mutex.withLock {
        records.cacheDescription(id, expectedPath, description) == 1
    }

    /** A completed capture may bypass an unrelated scan; its SQL update touches audio fields only. */
    fun finishRecording(id: Long, expectedPath: String,
        audio: RecordedAudioMetadata, amps: IntArray): Boolean =
        records.finishRecording(id, expectedPath, audio.duration, audio.format, audio.size,
            audio.sampleRate, audio.channelCount, audio.bitrate, converters.fromIntArray(amps)) == 1

    suspend fun prepareWaveform(id: Long): WaveformSource? = mutex.withLock {
        val record = records.getRecordById(id) ?: return@withLock null
        if (record.duration <= 0 || id == recorderPrefs.recordedRecordId) return@withLock null
        val audio = _snapshot.value.playbackLocation(record.path)
        WaveformSource(id, record.path, audio, record.duration, record.size, storage.digest(audio))
    }

    suspend fun saveWaveform(source: WaveformSource, amps: IntArray): Boolean = mutex.withLock {
        val record = records.getRecordById(source.recordId) ?: return@withLock false
        if (record.path != source.path || record.duration != source.duration || record.size != source.size ||
            storage.digest(_snapshot.value.playbackLocation(record.path)) != source.sha256) return@withLock false
        records.saveWaveform(source.recordId, source.path, source.duration, source.size,
            converters.fromIntArray(amps)) == 1
    }

    private fun exists(path: String) = files.exists(AudioLocation.parse(path))
    private fun deleteFile(path: String) = files.delete(AudioLocation.parse(path))

    // KTX edit(commit = true) discards the result. Do not publish a configuration
    // change until persistence succeeds: recording destinations must survive restart.
    @SuppressLint("UseKtx")
    private inline fun commitPreferences(update: SharedPreferences.Editor.() -> Unit) {
        check(preferences.edit().apply(update).commit())
    }

    private fun publish() {
        val entries = dao.all().associateBy { it.recordId }
        _snapshot.update { it.copy(entries = entries, revision = it.revision + 1) }
    }


    private fun errorMessage(error: Exception): String = context.getString(when {
        error is SecurityException -> R.string.library_permission_lost
        error is FileNotFoundException -> R.string.library_unavailable
        error.message?.contains("ENOSPC", true) == true -> R.string.library_no_space
        else -> R.string.library_transfer_failed
    })

    companion object { const val IMPORT_DIRECTORY = "Импорт" }

    private fun transferName(name: String): String {
        return TransferNames.create(name)
    }


}
