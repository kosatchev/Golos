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
import com.dimowner.audiorecorder.v2.transcription.TranscriptFiles
import com.dimowner.audiorecorder.v2.transcription.TranscriptFileConflict
import com.dimowner.audiorecorder.v2.transcription.TranscriptFileSaveResult
import javax.inject.Inject
import javax.inject.Singleton
import com.dimowner.audiorecorder.v2.editing.AudioEditAction
import com.dimowner.audiorecorder.v2.editing.LibraryEdits
import com.dimowner.audiorecorder.v2.editing.ORIGINALS_DIRECTORY

class LibraryFolderNotEmpty : IOException()
class LibraryFolderInUse : IOException()

@Singleton
class LibraryRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: AppDatabase,
    private val recorderPrefs: PrefsV2,
    private val migration: LibraryMigrationStatus,
) {
    private val preferences = context.getSharedPreferences("recording_library", Context.MODE_PRIVATE)
    private val dao get() = database.libraryDao()
    private val records get() = database.recordDao()
    private val storage = SafStorage(context)
    private val transcriptFiles = TranscriptFiles(context, database)
    private val edits = LibraryEdits(context, database, storage)
    private val mutex = Mutex()
    private val processing = ConcurrentHashMap.newKeySet<Long>()
    private val _snapshot = MutableStateFlow(LibrarySnapshot(
        externalMode = preferences.getBoolean("external", false),
        rootUri = preferences.getString("root", "") ?: "",
        recordingFolder = preferences.getString("folder", "") ?: "",
    ))
    val snapshot = _snapshot.asStateFlow()
    val selectedFolder = MutableStateFlow<String?>(null)
    val pendingOnly = MutableStateFlow(false)
    val hasRoots: Boolean get() = preferences.getStringSet("roots", emptySet()).orEmpty().isNotEmpty()

    fun beginProcessing(id: Long) { processing.add(id) }
    fun endProcessing(id: Long) { processing.remove(id) }

    suspend fun selectRoot(tree: String) = mutex.withLock {
        requireMigration()
        val folder = storage.rootDocument(tree)
        storage.children(folder) // Validate the grant before changing the working configuration.
        val roots = preferences.getStringSet("roots", emptySet()).orEmpty().toSet() + tree
        commitPreferences { putStringSet("roots", roots); putString("root", tree)
            putString("folder", folder); putString("folderPath", ""); putBoolean("external", true) }
        _snapshot.update { it.copy(externalMode = true, rootUri = tree, recordingFolder = folder, message = "") }
        selectedFolder.value = null
    }

    fun setExternalMode(enabled: Boolean) {
        if (enabled && _snapshot.value.rootUri.isBlank()) return
        if (enabled) requireMigration()
        commitPreferences { putBoolean("external", enabled) }
        _snapshot.update { it.copy(externalMode = enabled) }
    }

    fun selectFolder(uri: String?) {
        selectedFolder.value = uri
        pendingOnly.value = false
        val folder = _snapshot.value.folders.firstOrNull { it.uri == uri } ?: return
        commitPreferences { putString("root", folder.rootUri); putString("folder", folder.uri); putString("folderPath", folder.path) }
        _snapshot.update { it.copy(rootUri = folder.rootUri, recordingFolder = folder.uri) }
    }

    fun useRecordingFolder(uri: String) {
        requireMigration()
        val folder = _snapshot.value.folders.first { it.uri == uri }
        commitPreferences { putString("root", folder.rootUri); putString("folder", folder.uri)
            putString("folderPath", folder.path); putBoolean("external", true) }
        _snapshot.update { it.copy(rootUri = folder.rootUri, recordingFolder = folder.uri, externalMode = true) }
    }

    /** Called before recording starts: later settings changes cannot redirect this recording. */
    suspend fun prepareRecording(id: Long, source: String) {
        val state = _snapshot.value
        if (!state.externalMode || state.rootUri.isEmpty()) return
        requireMigration()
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
        requireMigration()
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
                    folderPath = IMPORT_DIRECTORY, sourcePath = file.absolutePath, targetName = file.name))
            }
        }
        onRegistered()
        dao.get(id)?.let { transfer(it) }
        publish()
        id
    }

    suspend fun manages(id: Long): Boolean = dao.get(id) != null || database.transcriptDao().get(id) != null || database.editDao().origin(id) != null

    suspend fun editRecord(id: Long, at: Long, action: AudioEditAction,
        cancellation: com.dimowner.audiorecorder.v2.editing.EditCancellation = com.dimowner.audiorecorder.v2.editing.EditCancellation(),
        onCommit: () -> Unit = {}, end: Long? = null, splitNames: List<String>? = null, sourceStart: Long = 0, segments: String? = null, output: com.dimowner.audiorecorder.v2.editing.AudioEditOutput = com.dimowner.audiorecorder.v2.editing.AudioEditOutput.AUTO): List<Long> = mutex.withLock {
        requireMigration()
        require(id != recorderPrefs.recordedRecordId)
        processing.add(id)
        _snapshot.update { it.copy(busy = true) }
        try {
            val coroutine = currentCoroutineContext()
            edits.apply(id, at, action, end = end, splitNames = splitNames, sourceStart = sourceStart, segments = segments, output = output, beforeCommit = { cancellation.commit(); onCommit() }) {
                coroutine.ensureActive(); cancellation.check()
            }
        } finally {
            processing.remove(id)
            _snapshot.update { it.copy(busy = false) }
            publish()
        }
    }

    // A read-only snapshot must not queue behind a full directory scan. An open stream survives
    // local renames; concurrent replacements are detected by the source hash before completion.
    suspend fun prepareTranscription(id: Long, target: File, checkCancelled: () -> Unit): Pair<RecordEntity, String> {
        requireMigration()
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

    suspend fun deleteTranscript(id: Long) = mutex.withLock {
        val bookmarks = database.bookmarkDao().get(id).map { it.bookmark() }
        if (bookmarks.isNotEmpty()) transcriptFiles.updateBookmarks(id, bookmarks, clearText = true)
        else { transcriptFiles.delete(id); database.transcriptDao().delete(id) }
        File(context.cacheDir, "transcript-share/$id").deleteRecursively()
        publish()
    }

    fun readTranscript(id: Long): String = transcriptFiles.read(id)
    fun readTimedTranscript(id: Long): com.dimowner.audiorecorder.v2.transcription.TimedTranscript? = transcriptFiles.readTimed(id)
    suspend fun discoverTranscriptFile(id: Long): Boolean = mutex.withLock {
        if (database.transcriptDao().get(id) != null) return@withLock false
        val record = records.getRecordById(id) ?: return@withLock false
        try {
            if (isDocumentPath(record.path)) {
                val entry = dao.get(id) ?: return@withLock false
                if (entry.state != LibraryEntry.READY) return@withLock false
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
        val resume = !force && existing != null && existing.engineId == engineId
        database.runInTransaction {
        if (force) database.transcriptDao().deleteTokens(id)
        database.transcriptDao().save(before.copy(state = com.dimowner.audiorecorder.v2.transcription.Transcript.QUEUED,
            error = "", batch = batch, phase = "preparing", audioDurationMs = record.duration, engineId = engineId,
            text = if (resume) before.text else "", progress = if (resume) before.progress else 0,
            completedSamples = if (resume) before.completedSamples else 0,
            alignmentJson = if (!force && (resume || before.state == com.dimowner.audiorecorder.v2.transcription.Transcript.DOCUMENT)) before.alignmentJson else ""))
        }
        true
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

    suspend fun keepExistingTranscriptFile(id: Long, path: String): TranscriptFileSaveResult = mutex.withLock {
        try { transcriptFiles.keepExisting(id, path); TranscriptFileSaveResult.Saved } catch (error: Exception) {
            Timber.w(error, "Could not link existing TXT; current transcript retained")
            transcriptFiles.failed(id, error)
            if (error is TranscriptFileConflict) TranscriptFileSaveResult.Conflict(error.fileName, error.path)
            else TranscriptFileSaveResult.Failed
        }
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
        if (!migration.complete()) {
            _snapshot.update { it.copy(message = context.getString(R.string.library_migration_pending)) }
            publish()
            return@withLock
        }
        _snapshot.update { it.copy(busy = true, message = "") }
        try {
            edits.recover()
            for (entry in dao.all()) {
                currentCoroutineContext().ensureActive()
                val record = records.getRecordById(entry.recordId) ?: continue
                if (record.isMovedToRecycle || record.duration <= 0 || entry.recordId == recorderPrefs.recordedRecordId ||
                    entry.recordId in processing) continue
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
            for (transcript in database.transcriptDao().finished()) {
                try { transcriptFiles.ensure(transcript.recordId) } catch (error: Exception) { transcriptFiles.failed(transcript.recordId, error) }
            }
        } finally {
            _snapshot.update { it.copy(busy = false) }
            publish()
        }
    }

    private suspend fun transfer(initial: LibraryEntry) {
        val coroutine = currentCoroutineContext()
        try {
            // The empty folder URI is a durable intent: retry creation when the tree grant returns.
            val prepared = if (initial.folderUri.isEmpty() && initial.folderPath == IMPORT_DIRECTORY) {
                val root = storage.rootDocument(initial.rootUri)
                val folder = storage.children(root).firstOrNull { it.isDirectory && it.name == IMPORT_DIRECTORY }?.uri
                    ?: storage.create(root, DocumentsContract.Document.MIME_TYPE_DIR, IMPORT_DIRECTORY)
                initial.copy(folderUri = folder).also { dao.save(it) }
            } else initial
            VerifiedTransfer(object : TransferPort {
                override fun save(entry: LibraryEntry) = dao.save(entry)
                override fun digest(path: String) = storage.digest(path) { coroutine.ensureActive() }
                override fun obtainTarget(entry: LibraryEntry): String {
                    coroutine.ensureActive()
                    // The random reservation name is persisted BEFORE createDocument. It also
                    // recovers a crash between document creation and persisting its URI.
                    val existing = storage.children(entry.folderUri).firstOrNull {
                        it.uri == entry.documentUri || it.name == entry.targetName
                    }
                    return existing?.uri ?: storage.create(entry.folderUri, mime(entry.targetName), entry.targetName)
                }
                override fun copy(source: String, target: String) = storage.copy(source, target) { coroutine.ensureActive() }
                override fun commit(entry: LibraryEntry) {
                    coroutine.ensureActive()
                    database.runInTransaction {
                        check(records.updateLocation(entry.recordId, entry.documentUri) == 1)
                        dao.save(entry)
                    }
                }
                override fun sourceExists(path: String) = exists(path)
                override fun deleteSource(path: String): Boolean {
                    coroutine.ensureActive()
                    transcriptFiles.ensure(initial.recordId)
                    return deleteFile(path)
                }
            }).run(prepared)
        } catch (cancel: CancellationException) { throw cancel
        } catch (error: Exception) {
            Timber.w(error, "Transfer failed for record %d; source retained", initial.recordId)
            dao.get(initial.recordId)?.let { dao.save(it.copy(error = errorMessage(error))) }
        }
        publish()
    }

    private suspend fun scan(root: String, seenDocuments: MutableSet<String>): List<LibraryFolder> {
        val coroutine = currentCoroutineContext()
        val rootDocument = storage.rootDocument(root)
        val discovered = mutableListOf<Pair<LibraryFolder, LibraryDocument>>()
        val folderDocuments = mutableMapOf<String, List<LibraryDocument>>()
        val pendingEdits = edits.pendingPaths()
        val folders = mutableListOf<LibraryFolder>()
        val queue = ArrayDeque<LibraryFolder>()
        queue.add(LibraryFolder(root, rootDocument, "", 0))
        val visited = mutableSetOf<String>()
        // Finish enumerating the WHOLE tree before declaring any record unavailable.
        while (queue.isNotEmpty()) {
            coroutine.ensureActive()
            val folder = queue.removeFirst()
            if (!visited.add(folder.uri)) continue
            folders += folder
            val children = storage.children(folder.uri)
            folderDocuments[folder.uri] = children
            for (doc in children.sortedBy { it.name.lowercase() }) {
                if (doc.isDirectory && doc.name != ORIGINALS_DIRECTORY) {
                    queue.add(LibraryFolder(root, doc.uri, listOf(folder.path, doc.name).filter { it.isNotEmpty() }.joinToString("/"), folder.depth + 1))
                } else if (SafStorage.supported(doc.name) && doc.size > 0 && SafStorage.identity(doc.uri) !in pendingEdits) discovered += folder to doc
            }
        }
        val entries = dao.all()
        val present = discovered.map { SafStorage.identity(it.second.uri) }.toSet()
        for (entry in entries.filter { it.rootUri == root && it.state == LibraryEntry.READY }) {
            dao.save(entry.copy(available = SafStorage.identity(entry.documentUri) in present))
        }
        val reserved = entries.filter { it.state != LibraryEntry.READY }
        val known = entries.filter { it.documentUri.isNotEmpty() }.associateBy { SafStorage.identity(it.documentUri) }
        val sourceIds = entries.filter { it.sourcePath.isNotEmpty() }.map { SafStorage.identity(it.sourcePath) }.toSet()
        fun discoverText(id: Long, folder: LibraryFolder, audio: LibraryDocument) {
            try { transcriptFiles.discover(id, audio.name, folderDocuments.getValue(folder.uri))
            } catch (cancel: CancellationException) { throw cancel
            } catch (error: Exception) { Timber.w(error, "Could not read a matching TXT during discovery") }
        }
        for ((folder, doc) in discovered) {
            coroutine.ensureActive()
            val identity = SafStorage.identity(doc.uri)
            if (!seenDocuments.add(identity)) continue
            if (reserved.any { it.folderUri == folder.uri && it.targetName == doc.name } ||
                identity in sourceIds) continue
            val existing = known[identity]
            val oldRecord = existing?.let { records.getRecordById(it.recordId) }
            if (oldRecord?.isMovedToRecycle == true || (existing != null && existing.recordId in processing)) continue
            if (existing != null && existing.sourcePath.isNotEmpty()) continue
            if (existing != null && doc.modified > 0 && existing.modified == doc.modified && oldRecord?.size == doc.size) {
                dao.save(existing.copy(rootUri = root, documentUri = doc.uri, folderUri = folder.uri, folderPath = folder.path, available = true))
                if (oldRecord.path != doc.uri) records.updateLocation(oldRecord.id, doc.uri)
                if (doc.name != existing.targetName && oldRecord.name != doc.name.substringBeforeLast('.')) {
                    records.updateLocationAndName(oldRecord.id, doc.uri, doc.name.substringBeforeLast('.'))
                }
                discoverText(oldRecord.id, folder, doc)
                continue
            }
            try {
                val metadata = storage.metadata(doc)
                val hash = storage.digest(doc.uri) { coroutine.ensureActive() }
                // A growing/copied file is picked up on a later refresh.
                val current = storage.stat(doc.uri)
                if (current.size != doc.size || current.modified != doc.modified) continue
                val candidates = entries.filter {
                    it.rootUri == root && it.state == LibraryEntry.READY && SafStorage.identity(it.documentUri) !in present &&
                        it.sha256 == hash && records.getRecordById(it.recordId)?.isMovedToRecycle == false
                }
                // Preserve notes and bookmarks on external moves only when identity is unambiguous.
                val matched = existing ?: candidates.singleOrNull()?.takeIf { candidate ->
                    discovered.count { it.second.size == doc.size && SafStorage.identity(it.second.uri) !in known } == 1
                }
                val previous = matched?.let { records.getRecordById(it.recordId) }
                val record = (previous ?: RecordEntity(
                    name = "", duration = 0, created = doc.modified, added = System.currentTimeMillis(),
                    removed = Long.MAX_VALUE, path = doc.uri, format = "", size = doc.size,
                    sampleRate = 0, channelCount = 0, bitrate = 0, isBookmarked = false,
                    isWaveformProcessed = false, isMovedToRecycle = false, amps = intArrayOf(),
                )).copy(
                    name = if (previous != null && matched?.targetName == doc.name) previous.name else doc.name.substringBeforeLast('.'),
                    path = doc.uri, duration = metadata.duration,
                    format = doc.name.substringAfterLast('.').lowercase(), size = doc.size,
                    sampleRate = metadata.sampleRate, channelCount = metadata.channels, bitrate = metadata.bitrate,
                    amps = if (previous != null && matched?.sha256 == hash) previous.amps else intArrayOf(),
                    isWaveformProcessed = previous?.isWaveformProcessed == true && matched?.sha256 == hash,
                )
                var recordId = 0L
                database.runInTransaction {
                    val id = if (previous == null) records.insertRecord(record) else {
                        records.updateRecord(record); previous.id
                    }
                    dao.save(LibraryEntry(
                        id, root, folder.uri, folder.path, documentUri = doc.uri, sha256 = hash,
                        state = LibraryEntry.READY, modified = doc.modified, targetName = doc.name,
                    ))
                    recordId = id
                }
                discoverText(recordId, folder, doc)
            } catch (cancel: CancellationException) { throw cancel
            } catch (error: Exception) {
                Timber.w(error, "Skipping incomplete or unsupported audio document")
            }
        }
        return folders
    }

    suspend fun createFolder(parent: String, name: String) = mutex.withLock {
        require(SafStorage.validName(name))
        require(_snapshot.value.folders.any { it.uri == parent })
        require(storage.children(parent).none { it.name == name })
        storage.create(parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
    }

    suspend fun deleteEmptyFolder(uri: String) = mutex.withLock {
        requireMigration()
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
        if (selectedFolder.value?.let { SafStorage.identity(it) } == identity) selectedFolder.value = parent.uri
        _snapshot.update { it.copy(
            rootUri = if (deletingRecordingFolder) parent.rootUri else it.rootUri,
            recordingFolder = if (deletingRecordingFolder) parent.uri else it.recordingFolder,
            folders = it.folders.filterNot { child -> SafStorage.identity(child.uri) == identity },
        ) }
        publish()
    }

    suspend fun moveRecord(id: Long, destination: String) = moveRecords(listOf(id), destination)

    suspend fun moveRecords(ids: List<Long>, destination: String) = mutex.withLock {
        requireMigration()
        require(ids.isNotEmpty())
        val folder = _snapshot.value.folders.first { it.uri == destination }
        // Validate the whole selection before reserving any transfer. Files are copied
        // later by the existing verified-transfer service, with per-record recovery.
        val transfers = ids.distinct().mapNotNull { id ->
            val record = requireNotNull(records.getRecordById(id))
            require(!record.isMovedToRecycle && record.duration > 0 &&
                id != recorderPrefs.recordedRecordId && id !in processing)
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
        require(SafStorage.validName(newName))
        val entry = dao.get(id)
        require(entry == null || entry.sourcePath.isEmpty() || entry.state == LibraryEntry.WAITING)
        val record = records.getRecordById(id) ?: return@withLock false
        if (record.name == newName) return@withLock true
        val extension = record.format
        val oldAudioName = if (isDocumentPath(record.path)) storage.stat(record.path).name else File(record.path).name
        val textRename = transcriptFiles.renameBeforeAudio(id, newName)
        var renamed: String? = null
        try {
            renamed = if (isDocumentPath(record.path)) {
                require(storage.children(requireNotNull(entry).folderUri).none { it.name == "$newName.$extension" && it.uri != record.path })
                storage.rename(record.path, "$newName.$extension")
            } else {
                val old = File(record.path)
                val target = File(old.parentFile, "$newName.${old.extension}")
                require(!target.exists())
                check(old.renameTo(target))
                target.absolutePath
            }
            val destination = requireNotNull(renamed)
            database.runInTransaction {
                check(records.updateLocationAndName(id, destination, newName) == 1)
                if (entry != null) dao.save(if (entry.state == LibraryEntry.READY) entry.copy(documentUri = destination) else entry.copy(sourcePath = destination))
            }
        } catch (error: Exception) {
            if (renamed != null) try {
                val restored = if (isDocumentPath(renamed)) storage.rename(renamed, oldAudioName) else {
                    check(File(renamed).renameTo(File(record.path))); record.path
                }
                records.updateLocationAndName(id, restored, record.name)
            } catch (rollback: Exception) { Timber.e(rollback, "Audio rename rollback failed") }
            try { transcriptFiles.rollbackRename(id, textRename) } catch (rollback: Exception) { Timber.e(rollback, "TXT rename rollback failed") }
            throw error
        }
        publish()
        true
    }

    suspend fun deleteRecord(id: Long): Boolean = mutex.withLock {
        val record = records.getRecordById(id) ?: return@withLock false
        val entry = dao.get(id)
        val reserved = if (entry != null && entry.state != LibraryEntry.READY && entry.documentUri.isEmpty()) {
            storage.children(entry.folderUri).firstOrNull { it.name == entry.targetName }?.uri.orEmpty()
        } else ""
        val deleted = edits.deleteRecord(id) removeFiles@ {
            for (path in setOf(entry?.documentUri.orEmpty(), reserved, record.path, entry?.sourcePath.orEmpty()).filter { it.isNotEmpty() }) {
                if (exists(path) && !deleteFile(path)) return@removeFiles false
            }
            transcriptFiles.delete(id)
            true
        }
        publish()
        deleted
    }

    private fun storageName(path: String, name: String, extension: String): String =
        if (isDocumentPath(path)) "$name.$extension" else File(path).name

    suspend fun recoverEdits() = mutex.withLock { edits.recover(); publish() }

    /** Prevent a stale ViewModel copy from overwriting a location committed by a transfer. */
    suspend fun updateRecord(record: RecordEntity): Boolean {
        // Completing a new recording must not wait for an unrelated library scan/copy.
        val before = records.getRecordById(record.id) ?: return false
        if (before.duration == 0L || record.id == recorderPrefs.recordedRecordId || record.id in processing) {
            return records.updateRecord(record.copy(path = before.path, name = before.name)) == 1
        }
        return mutex.withLock {
            val current = records.getRecordById(record.id) ?: return@withLock false
            records.updateRecord(record.copy(path = current.path, name = current.name)) == 1
        }
    }

    private fun exists(path: String): Boolean = if (!isDocumentPath(path)) File(path).exists() else {
        context.contentResolver.query(path.toUri(), arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
            ?.use { it.moveToFirst() } ?: throw IOException("Document provider unavailable")
    }

    private fun deleteFile(path: String): Boolean = if (isDocumentPath(path)) storage.delete(path) else {
        val file = File(path)
        com.dimowner.audiorecorder.v2.audio.AacFrameIndex.delete(file)
        file.delete()
    }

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

    private fun requireMigration() { if (!migration.complete()) throw LibraryMigrationPending() }

    private fun errorMessage(error: Exception): String = context.getString(when {
        error is SecurityException -> R.string.library_permission_lost
        error is FileNotFoundException -> R.string.library_unavailable
        error.message?.contains("ENOSPC", true) == true -> R.string.library_no_space
        else -> R.string.library_transfer_failed
    })

    companion object { const val IMPORT_DIRECTORY = "Импорт" }

    private fun transferName(name: String): String {
        val file = File(name)
        return "${file.nameWithoutExtension.take(120)} (${UUID.randomUUID().toString().take(8)}).${file.extension}"
    }

    private fun mime(name: String) = when (name.substringAfterLast('.').lowercase()) {
        "wav" -> "audio/wav"
        "3gp" -> "audio/3gpp"
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "ogg", "opus" -> "audio/ogg"
        else -> "audio/mp4"
    }
}
