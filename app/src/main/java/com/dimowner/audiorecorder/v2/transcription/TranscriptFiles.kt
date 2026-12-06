package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import android.net.Uri
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.RecordFailure
import com.dimowner.audiorecorder.v2.data.RecordOperationRejected
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.library.LibraryEntry
import com.dimowner.audiorecorder.v2.library.LibraryDocument
import com.dimowner.audiorecorder.v2.library.SafStorage
import com.dimowner.audiorecorder.v2.library.isDocumentPath
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class TranscriptFileConflict(val fileName: String, val path: String) : IOException("A different transcript file already exists")

sealed interface TranscriptFileSaveResult {
    data object Saved : TranscriptFileSaveResult
    data class Conflict(val fileName: String, val path: String) : TranscriptFileSaveResult
    data object Failed : TranscriptFileSaveResult
}

/** Mutations run under LibraryRepository's lock, alongside audio rename/move/delete. */
class TranscriptFiles(private val context: Context, private val database: AppDatabase) {
    private val dao get() = database.transcriptDao()
    private val storage = SafStorage(context)

    private fun size(path: String, knownSize: Long): Long = if (knownSize >= 0) knownSize
        else if (isDocumentPath(path)) storage.stat(path).size else File(path).length()

    private fun readDocumentFile(path: String, knownSize: Long = -1): TimedTranscript {
        val length = size(path, knownSize)
        TranscriptInput.checkSize(length)
        return TranscriptInput.reader(storage.input(path), length).use { TimedTranscript.decode(it) }
    }

    private fun readPlainText(path: String, knownSize: Long = -1): String {
        val length = size(path, knownSize)
        TranscriptInput.checkSize(length)
        return TranscriptInput.text(storage.input(path), length)
    }

    fun read(id: Long, audioHash: String? = null): String {
        val transcript = requireNotNull(dao.get(id))
        // A pending clear may still reference the old TXT until its empty document is published.
        if (transcript.state == Transcript.DOCUMENT) return ""
        val path = if (transcript.fileError.isNotEmpty()) transcript.previousSidecarPath else transcript.sidecarPath
        var document: TimedTranscript? = null
        val fromFile = if (path.isEmpty()) null else try {
            if (isTimedPath(path)) {
                document = readDocumentFile(path)
                document.text
            } else readPlainText(path)
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
        } catch (_: Exception) { null }
        if (fromFile == null && transcript.alignmentJson.isNotBlank()) document = TimedTranscript.decode(transcript.alignmentJson)
        // A readable sidecar can be newer than Room. Validate the text actually returned;
        // an invalid identity must never be swallowed by the unreadable-file fallback.
        if (document != null) checkSource(id, document.sourceHash, document.durationMs, audioHash)
        else if (transcript.sourceHash.isNotEmpty()) checkSource(id, transcript.sourceHash,
            transcript.audioDurationMs.takeIf { it > 0 }, audioHash)
        return fromFile ?: transcript.text
    }

    private fun checkSource(id: Long, hash: String, duration: Long?, audioHash: String? = null) {
        val record = database.recordDao().getRecordById(id)
            ?: throw RecordOperationRejected(RecordFailure.NOT_FOUND)
        if (hash.isEmpty() || duration != null && duration != record.duration ||
            hash != (audioHash ?: storage.digest(record.path)))
            throw RecordOperationRejected(RecordFailure.SOURCE_CHANGED)
    }

    private fun isTimedPath(path: String): Boolean = TimedTranscript.isDocumentName(if (isDocumentPath(path)) storage.stat(path).name else File(path).name)

    private fun cachedDocument(transcript: Transcript): TimedTranscript? = transcript.alignmentJson
        .takeIf { it.isNotBlank() }?.let { json -> TimedTranscript.decode(json).let { document ->
            document.copy(tokens = dao.tokenRows(transcript.recordId).map { it.token() }.ifEmpty { document.tokens },
                bookmarks = database.bookmarkDao().get(transcript.recordId).map { it.bookmark() })
        } }

    /** Audio identity is checked on IO, never on animation frames. */
    fun readDocument(id: Long): TimedTranscript? {
        val transcript = dao.get(id) ?: return null
        val record = database.recordDao().getRecordById(id) ?: return null
        val path = transcript.sidecarPath
        val fromFile = if (path.isNotEmpty()) try {
            if (isTimedPath(path)) readDocumentFile(path) else null
        } catch (_: Exception) { null } else null
        val cached = cachedDocument(transcript)
        val document = when {
            transcript.fileError.isNotEmpty() -> cached ?: fromFile
            transcript.state == Transcript.DONE && transcript.phase == "saving" && cached != null ->
                if (fromFile?.sourceHash == cached.sourceHash && fromFile.durationMs == cached.durationMs) cached.copy(bookmarks = fromFile.bookmarks) else cached
            cached?.hasRecognition == true && fromFile?.hasRecognition == false && cached.sourceHash == fromFile.sourceHash && cached.durationMs == fromFile.durationMs ->
                cached.copy(bookmarks = fromFile.bookmarks)
            else -> fromFile ?: cached
        }
        return document?.takeIf { it.durationMs == record.duration && it.sourceHash.isNotEmpty() && it.sourceHash == storage.digest(record.path) }
    }

    fun readTimed(id: Long): TimedTranscript? = if (dao.get(id)?.state == Transcript.DONE)
        readDocument(id)?.takeIf { it.hasRecognition } else null

    fun reloadBookmarks(id: Long) {
        val row = dao.get(id) ?: return
        if (row.fileError.isNotEmpty()) ensure(id)
        val document = readDocument(id)
        if (document != null) database.bookmarkDao().replace(id, document.bookmarks)
        else if (row.alignmentJson.isNotBlank() || row.sidecarPath.isNotEmpty() && isTimedPath(row.sidecarPath))
            throw IOException("Document does not match this audio")
    }

    fun failed(id: Long, failure: Exception? = null) {
        val message = if (failure is TranscriptFileConflict) context.getString(R.string.transcription_file_exists, failure.fileName)
            else context.getString(R.string.transcription_file_failed)
        dao.get(id)?.let { transcript -> dao.fileState(id, transcript.sidecarPath,
            if (failure is TranscriptFileConflict) transcript.previousSidecarPath.ifEmpty { transcript.sidecarPath } else transcript.previousSidecarPath, message) }
    }

    /** Previous text is retained until a replacement has been written and hash-verified. */
    fun ensure(id: Long, replaceExisting: String? = null) {
        val row = dao.get(id) ?: return
        if (row.state !in listOf(Transcript.DONE, Transcript.DOCUMENT) && (row.fileError.isNotEmpty() || row.sidecarPath.isNotEmpty()))
            updateBookmarks(id, database.bookmarkDao().get(id).map { it.bookmark() })
        else save(id, replaceExisting = replaceExisting)
    }

    /** Adopt only the exact file the user chose; do not modify its contents. */
    fun keepExisting(id: Long, path: String) = save(id, keepExisting = path)

    /** Directory discovery imports text without starting recognition or writing to the file. */
    fun discover(id: Long, audioName: String, children: List<LibraryDocument>): Boolean {
        if (dao.get(id) != null) return false
        val record = database.recordDao().getRecordById(id) ?: return false
        if (record.isMovedToRecycle || record.duration <= 0) return false
        val stem = audioName.substringBeforeLast('.', audioName)
        val exact = matchingFile(audioName, children, TimedTranscript.EXTENSION)
        // Legacy stem-only documents are ambiguous when two audio formats share a name.
        val uniqueStem = children.count { !it.isDirectory && SafStorage.supported(it.name) &&
            it.name.substringBeforeLast('.', it.name).equals(stem, ignoreCase = true) } <= 1
        val existing = exact ?: if (uniqueStem) matchingFile(audioName, children, TimedTranscript.LEGACY_EXTENSION)
            ?: matchingFile(audioName, children, ".txt") ?: return false else return false
        val timed = if (TimedTranscript.isDocumentName(existing.name)) readDocumentFile(existing.uri, existing.size) else null
        if (timed != null && (timed.durationMs != record.duration || timed.sourceHash.isEmpty() ||
                timed.sourceHash != storage.digest(record.path))) return false
        val text = timed?.text ?: readPlainText(existing.uri, existing.size)
        var linked = false
        database.runInTransaction {
            if (dao.get(id) == null) {
                dao.save(Transcript(id, state = if (timed?.hasRecognition == false) Transcript.DOCUMENT else Transcript.DONE, progress = if (timed?.hasRecognition == false) 0 else 100, text = text,
                    sidecarPath = existing.uri, audioDurationMs = record.duration, alignmentJson = timed?.metadataJson().orEmpty(),
                    sourceHash = timed?.sourceHash ?: database.libraryDao().get(id)?.sha256.orEmpty(), engineId = timed?.engineId ?: Transcript.EXISTING_TEXT))
                if (timed != null) {
                    dao.insertTokens(timed.tokens.rows(id))
                    database.bookmarkDao().replace(id, timed.bookmarks)
                }
                linked = true
            }
        }
        return linked
    }

    private fun save(id: Long, replaceExisting: String? = null, keepExisting: String? = null) {
        var transcript = dao.get(id) ?: return
        if (transcript.state !in listOf(Transcript.DONE, Transcript.DOCUMENT)) return
        val record = database.recordDao().getRecordById(id) ?: return
        if (record.isMovedToRecycle) return
        val external = isDocumentPath(record.path)
        val audioName: String
        val directory: String
        if (external) {
            val entry = requireNotNull(database.libraryDao().get(id))
            require(entry.state == LibraryEntry.READY)
            audioName = storage.stat(record.path).name
            directory = entry.folderUri
        } else {
            audioName = File(record.path).name
            directory = File(record.path).parent!!
        }
        val suffix = if (transcript.alignmentJson.isNotBlank()) TimedTranscript.EXTENSION else ".txt"
        val name = documentName(audioName, suffix)
        val existing = if (external) matchingFile(audioName, storage.children(directory), suffix)?.uri
            else File(directory, name).takeIf { it.exists() }?.absolutePath
        if (keepExisting != null) {
            if (existing == null) throw java.io.FileNotFoundException(name)
            if (!sameFile(existing, keepExisting)) throw TranscriptFileConflict(name, existing)
            val timed = if (suffix == TimedTranscript.EXTENSION) readDocumentFile(existing) else null
            val hash = storage.digest(record.path)
            if (timed != null) require(timed.sourceHash == hash && timed.durationMs == record.duration)
            val text = timed?.text ?: readPlainText(existing)
            val previous = transcript.previousSidecarPath.ifEmpty { transcript.sidecarPath }
            database.runInTransaction {
                dao.update(transcript.copy(text = text, state = if (timed?.hasRecognition == false) Transcript.DOCUMENT else Transcript.DONE, sidecarPath = existing,
                    previousSidecarPath = previous.takeUnless { sameFile(it, existing) }.orEmpty(),
                    engineId = timed?.engineId ?: Transcript.EXISTING_TEXT, alignmentJson = timed?.metadataJson().orEmpty(),
                    sourceHash = hash, audioDurationMs = record.duration, fileError = ""))
                dao.deleteTokens(id)
                if (timed != null) { dao.insertTokens(timed.tokens.rows(id)); database.bookmarkDao().replace(id, timed.bookmarks) }
            }
            return
        }
        val ownsExisting = existing != null && sameFile(existing, transcript.sidecarPath)
        val savedDocument = if (suffix == TimedTranscript.EXTENSION && existing != null) try {
            readDocumentFile(existing)
        } catch (_: Exception) { null } else null
        val cached = cachedDocument(transcript)
        if (existing != null && suffix == TimedTranscript.EXTENSION && savedDocument == null &&
            (transcript.fileError.isEmpty() || sameFile(transcript.previousSidecarPath, transcript.sidecarPath)) &&
            !sameFile(existing, replaceExisting.orEmpty())) throw TranscriptFileConflict(name, existing)
        if (savedDocument != null && cached != null && savedDocument.bookmarks.isNotEmpty() &&
            (savedDocument.sourceHash != cached.sourceHash || savedDocument.durationMs != cached.durationMs) &&
            !sameFile(existing.orEmpty(), replaceExisting.orEmpty())) throw TranscriptFileConflict(name, requireNotNull(existing))
        val needsRecognition = suffix == TimedTranscript.EXTENSION && cached != null &&
            (savedDocument == null || cached.hasRecognition && (!savedDocument.hasRecognition || transcript.phase == "saving"))
        if (ownsExisting && transcript.fileError.isEmpty() && transcript.previousSidecarPath.isEmpty() && !needsRecognition) {
            // The same document can be reached through overlapping Android folder grants.
            if (existing != transcript.sidecarPath) dao.update(transcript.copy(sidecarPath = existing!!))
            return
        }
        if (existing != null && !ownsExisting && !sameFile(existing, replaceExisting.orEmpty())) throw TranscriptFileConflict(name, existing)
        val timedDocument = if (suffix == TimedTranscript.EXTENSION) readDocument(id)
            ?: cachedDocument(transcript) else null
        if (timedDocument != null) checkSource(id, timedDocument.sourceHash, timedDocument.durationMs)
        else if (transcript.sourceHash.isNotEmpty()) checkSource(id, transcript.sourceHash,
            transcript.audioDurationMs.takeIf { it > 0 })
        val text = timedDocument?.text ?: if (transcript.phase == "saving") transcript.text else read(id)
        val target = existing ?: if (external) storage.create(directory, if (suffix == TimedTranscript.EXTENSION) TimedTranscript.MIME_TYPE else "text/plain", name) else File(directory, name).absolutePath
        if (target != transcript.sidecarPath) transcript = transcript.copy(
            previousSidecarPath = if (sameFile(target, transcript.sidecarPath)) transcript.previousSidecarPath
                else transcript.previousSidecarPath.ifEmpty { transcript.sidecarPath }, sidecarPath = target)
        transcript = transcript.copy(fileError = context.getString(R.string.transcription_file_pending))
        dao.update(transcript)
        val data = (timedDocument?.encode() ?: text).toByteArray(Charsets.UTF_8)
        if (external) {
            (context.contentResolver.openOutputStream(Uri.parse(target), "wt") ?: throw IOException("Transcript write unavailable"))
                .use { it.write(data); it.flush() }
        } else File(target).outputStream().use { it.write(data); it.fd.sync() }
        val expected = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        check(storage.digest(target) == expected) { "Transcript verification failed" }
        val previous = transcript.previousSidecarPath
        if (previous.isNotEmpty() && !sameFile(previous, target) &&
            !(suffix == TimedTranscript.EXTENSION && !isTimedPath(previous))) deletePath(previous)
        database.runInTransaction {
            dao.update(transcript.copy(previousSidecarPath = "", fileError = "", text = text,
                alignmentJson = timedDocument?.metadataJson() ?: transcript.alignmentJson, phase = "saved"))
            if (timedDocument != null) {
                dao.deleteTokens(id)
                dao.insertTokens(timedDocument.tokens.rows(id))
                database.bookmarkDao().replace(id, timedDocument.bookmarks)
            }
        }
    }

    fun updateBookmarks(id: Long, bookmarks: List<AudioBookmark>, clearText: Boolean = false, beforeCommit: () -> Unit = {},
        transform: ((TimedTranscript) -> TimedTranscript)? = null, onCommitted: () -> Unit = {}) {
        val record = requireNotNull(database.recordDao().getRecordById(id))
        require(!record.isMovedToRecycle && record.duration > 0)
        val external = isDocumentPath(record.path)
        val directory = if (external) requireNotNull(database.libraryDao().get(id)).also { require(it.state == LibraryEntry.READY) }.folderUri
            else requireNotNull(File(record.path).parent)
        val audioName = if (external) storage.stat(record.path).name else File(record.path).name
        val children = if (external) storage.children(directory) else File(directory).listFiles().orEmpty().map {
            LibraryDocument(it.path, it.name, if (it.isDirectory) android.provider.DocumentsContract.Document.MIME_TYPE_DIR else "", it.length(), it.lastModified())
        }
        if (dao.get(id) == null) discover(id, audioName, children)
        val initial = dao.get(id)
        val name = TimedTranscript.fileName(audioName)
        val existing = matchingFile(audioName, children, TimedTranscript.EXTENSION)?.uri
        val hash = storage.digest(record.path)
        val fileDocument = existing?.let { path -> try {
            readDocumentFile(path)
        } catch (_: Exception) { null } }
        val owns = existing != null && initial?.let { sameFile(existing, it.sidecarPath) } == true
        if (existing != null && fileDocument == null && (initial == null || initial.fileError.isEmpty() ||
            sameFile(initial.previousSidecarPath, initial.sidecarPath))) throw TranscriptFileConflict(name, existing)
        if (existing != null && !owns && (fileDocument == null || fileDocument.sourceHash != hash || fileDocument.durationMs != record.duration))
            throw TranscriptFileConflict(name, existing)
        if (fileDocument != null && (fileDocument.sourceHash != hash || fileDocument.durationMs != record.duration) &&
            !(clearText && owns && bookmarks.isEmpty() && fileDocument.bookmarks.isEmpty()))
            throw TranscriptFileConflict(name, existing!!)
        val empty = TimedTranscript(text = "", sourceHash = hash, durationMs = record.duration, engineId = "", completedSamples = 0, tokens = emptyList())
        val linkedDocument = initial?.sidecarPath?.takeIf { it.isNotEmpty() }?.let { path -> try {
            if (isTimedPath(path)) readDocumentFile(path) else null
        } catch (_: Exception) { null } }
        val bookmarkDocument = fileDocument ?: linkedDocument
        if (clearText && bookmarkDocument?.bookmarks?.isNotEmpty() == true &&
            (bookmarkDocument.sourceHash != hash || bookmarkDocument.durationMs != record.duration))
            throw TranscriptFileConflict(name, existing ?: requireNotNull(initial).sidecarPath)
        val base = if (clearText) empty else if (initial?.fileError?.isNotEmpty() == true && initial.state in listOf(Transcript.DONE, Transcript.DOCUMENT)) cachedDocument(initial) ?: empty
            else fileDocument ?: linkedDocument ?: initial?.takeIf { it.state == Transcript.DONE }?.let { cachedDocument(it) ?:
                empty.copy(text = read(id), engineId = Transcript.EXISTING_TEXT) } ?: empty
        require(base.sourceHash == hash && base.durationMs == record.duration)
        // A normal clear preserves external bookmark edits. An unpublished Room patch stays authoritative.
        val keptBookmarks = if (clearText && initial?.fileError.isNullOrEmpty() && bookmarkDocument != null &&
            bookmarkDocument.sourceHash == hash && bookmarkDocument.durationMs == record.duration) bookmarkDocument.bookmarks else bookmarks
        val document = (transform?.invoke(base) ?: base).copy(version = 2, bookmarks = keptBookmarks.numberedOrder()).validated()
        val previousHashes = listOfNotNull(initial?.sidecarPath, initial?.previousSidecarPath).filter(String::isNotEmpty).associateWith { path ->
            try { if (isTimedPath(path)) storage.digest(path) else null } catch (_: IOException) { null }
        }
        beforeCommit()
        val target = existing ?: if (external) storage.create(directory, TimedTranscript.MIME_TYPE, name) else File(directory, name).path
        try { beforeCommit() }
        catch (cancel: kotlinx.coroutines.CancellationException) {
            if (external && existing == null) try { deletePath(target) } catch (cleanup: Exception) { timber.log.Timber.w(cleanup) }
            throw cancel
        }
        val previous = initial?.sidecarPath.orEmpty().takeIf { it.isNotEmpty() && !sameFile(it, target) }
            ?: initial?.previousSidecarPath.orEmpty()
        val previousHash = previousHashes[previous]
        val pending = context.getString(R.string.transcription_file_pending)
        try {
            database.runInTransaction {
                val current = dao.get(id)
                if (current == null || clearText || current.state in listOf(Transcript.DOCUMENT, Transcript.DONE)) {
                    dao.save((current ?: Transcript(id)).copy(state = if (document.hasRecognition) Transcript.DONE else Transcript.DOCUMENT,
                        text = document.text, progress = if (document.hasRecognition) 100 else 0,
                        completedSamples = document.completedSamples, sourceHash = hash, engineId = document.engineId,
                        alignmentJson = document.metadataJson(), audioDurationMs = record.duration,
                        alignmentRevision = (current?.alignmentRevision ?: 0) + if (transform != null) 1 else 0,
                        sidecarPath = target, previousSidecarPath = previous, fileError = pending))
                    dao.deleteTokens(id); dao.insertTokens(document.tokens.rows(id))
                } else dao.fileState(id, target, previous.ifEmpty { current.previousSidecarPath }, pending)
                database.bookmarkDao().replace(id, document.bookmarks)
                onCommitted()
            }
        } catch (failure: Exception) {
            // A cancelled/rejected transaction must not leave a newly created empty provider file.
            if (external && existing == null) try { deletePath(target) }
                catch (cleanup: Exception) { timber.log.Timber.w(cleanup) }
            throw failure
        }
        val bytes = document.encode().toByteArray(Charsets.UTF_8)
        if (external) (context.contentResolver.openOutputStream(Uri.parse(target), "wt") ?: throw IOException("Document write unavailable"))
            .use { it.write(bytes); it.flush() }
        else {
            val temporary = File(directory, ".golos-${java.util.UUID.randomUUID()}.tmp")
            try {
                temporary.outputStream().use { it.write(bytes); it.flush(); it.fd.sync() }
                check(temporary.renameTo(File(target)))
            } finally { temporary.delete() }
        }
        val expected = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(storage.digest(target) == expected) { "Document verification failed" }
        if (previousHash != null && storage.digest(previous) == previousHash) deletePath(previous)
        dao.fileState(id, target, "", "")
    }

    private fun deletePath(path: String) {
        if (isDocumentPath(path)) {
            try { check(storage.delete(path)) } catch (_: java.io.FileNotFoundException) { /* Already removed. */ }
        } else {
            val file = File(path)
            if (file.exists()) check(file.delete())
        }
    }

    private fun sameFile(first: String, second: String) = first.isNotEmpty() && second.isNotEmpty() &&
        SafStorage.identity(first) == SafStorage.identity(second)

    private fun documentName(audioName: String, suffix: String) = if (suffix == TimedTranscript.EXTENSION)
        TimedTranscript.fileName(audioName) else audioName.substringBeforeLast('.', audioName) + suffix

    private fun matchingFile(audioName: String, children: List<LibraryDocument>, suffix: String): LibraryDocument? {
        val name = documentName(audioName, suffix)
        val matches = children.filter { !it.isDirectory && it.name.equals(name, ignoreCase = true) }
        return matches.firstOrNull { it.name == name } ?: matches.singleOrNull()
    }

    fun delete(id: Long) {
        dao.get(id)?.let { transcript ->
            listOf(transcript.sidecarPath, transcript.previousSidecarPath).filter { it.isNotEmpty() }
                .distinctBy(SafStorage::identity).forEach(::deletePath)
        }
    }
}
