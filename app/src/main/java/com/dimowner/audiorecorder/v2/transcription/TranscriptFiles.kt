package com.dimowner.audiorecorder.v2.transcription

import android.content.Context
import android.net.Uri
import com.dimowner.audiorecorder.R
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

    fun read(id: Long): String {
        val transcript = requireNotNull(dao.get(id))
        val path = if (transcript.fileError.isNotEmpty()) transcript.previousSidecarPath else transcript.sidecarPath
        return if (path.isEmpty()) transcript.text else try {
            val contents = storage.input(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (isTimedPath(path)) TimedTranscript.decode(contents).text else contents
        } catch (_: Exception) { transcript.text }
    }

    private fun isTimedPath(path: String): Boolean = (if (isDocumentPath(path)) storage.stat(path).name
        else File(path).name).endsWith(TimedTranscript.EXTENSION, true)

    private fun cachedDocument(transcript: Transcript): TimedTranscript? = transcript.alignmentJson
        .takeIf { it.isNotBlank() }?.let { json -> TimedTranscript.decode(json).let { document ->
            document.copy(tokens = dao.tokenRows(transcript.recordId).map { it.token() }.ifEmpty { document.tokens })
        } }

    /** Audio identity is checked on IO when a track is loaded, never on animation frames. */
    fun readTimed(id: Long): TimedTranscript? {
        val transcript = dao.get(id)?.takeIf { it.state == Transcript.DONE } ?: return null
        val record = database.recordDao().getRecordById(id) ?: return null
        val path = if (transcript.fileError.isNotEmpty()) transcript.previousSidecarPath else transcript.sidecarPath
        val fromFile = if (path.isNotEmpty()) try {
            if (isTimedPath(path)) storage.input(path).bufferedReader(Charsets.UTF_8).use { TimedTranscript.decode(it.readText()) }
            else null
        } catch (_: IOException) { null } else null
        val document = fromFile ?: cachedDocument(transcript) ?: return null
        return document.takeIf { it.durationMs == record.duration && it.sourceHash.isNotEmpty() &&
            it.sourceHash == storage.digest(record.path) }
    }

    fun failed(id: Long, failure: Exception? = null) {
        val message = if (failure is TranscriptFileConflict) context.getString(R.string.transcription_file_exists, failure.fileName)
            else context.getString(R.string.transcription_file_failed)
        dao.get(id)?.let { transcript -> dao.update(transcript.copy(fileError = message,
            previousSidecarPath = if (failure is TranscriptFileConflict) transcript.previousSidecarPath.ifEmpty { transcript.sidecarPath }
                else transcript.previousSidecarPath)) }
    }

    /** Previous text is retained until a replacement has been written and hash-verified. */
    fun ensure(id: Long, replaceExisting: String? = null) = save(id, replaceExisting = replaceExisting)

    /** Adopt only the exact file the user chose; do not modify its contents. */
    fun keepExisting(id: Long, path: String) = save(id, keepExisting = path)

    /** Directory discovery imports text without starting recognition or writing to the file. */
    fun discover(id: Long, audioName: String, children: List<LibraryDocument>): Boolean {
        if (dao.get(id) != null) return false
        val record = database.recordDao().getRecordById(id) ?: return false
        if (record.isMovedToRecycle || record.duration <= 0) return false
        val stem = audioName.substringBeforeLast('.', audioName)
        // Two audio formats with the same stem cannot unambiguously own one TXT.
        if (children.count { !it.isDirectory && SafStorage.supported(it.name) &&
                it.name.substringBeforeLast('.', it.name).equals(stem, ignoreCase = true) } > 1) return false
        val existing = matchingFile(audioName, children, TimedTranscript.EXTENSION)
            ?: matchingFile(audioName, children, ".txt") ?: return false
        val contents = storage.input(existing.uri).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val timed = if (existing.name.endsWith(TimedTranscript.EXTENSION, true)) TimedTranscript.decode(contents) else null
        if (timed != null && (timed.durationMs != record.duration || timed.sourceHash.isEmpty() ||
                timed.sourceHash != storage.digest(record.path))) return false
        val text = timed?.text ?: contents
        var linked = false
        database.runInTransaction {
            if (dao.get(id) == null) {
                dao.save(Transcript(id, state = Transcript.DONE, progress = 100, text = text,
                    sidecarPath = existing.uri, audioDurationMs = record.duration, alignmentJson = timed?.metadataJson().orEmpty(),
                    sourceHash = timed?.sourceHash ?: database.libraryDao().get(id)?.sha256.orEmpty(), engineId = timed?.engineId ?: Transcript.EXISTING_TEXT))
                if (timed != null) dao.insertTokens(timed.tokens.rows(id))
                linked = true
            }
        }
        return linked
    }

    private fun save(id: Long, replaceExisting: String? = null, keepExisting: String? = null) {
        var transcript = dao.get(id) ?: return
        if (transcript.state != Transcript.DONE) return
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
        val name = audioName.substringBeforeLast('.', audioName) + suffix
        val existing = if (external) matchingFile(audioName, storage.children(directory), suffix)?.uri
            else File(directory, name).takeIf { it.exists() }?.absolutePath
        if (keepExisting != null) {
            if (existing == null) throw java.io.FileNotFoundException(name)
            if (!sameFile(existing, keepExisting)) throw TranscriptFileConflict(name, existing)
            val contents = storage.input(existing).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val timed = if (suffix == TimedTranscript.EXTENSION) TimedTranscript.decode(contents) else null
            if (timed != null) require(timed.sourceHash == storage.digest(record.path) && timed.durationMs == record.duration)
            val text = timed?.text ?: contents
            val previous = transcript.previousSidecarPath.ifEmpty { transcript.sidecarPath }
            database.runInTransaction {
                dao.update(transcript.copy(text = text, sidecarPath = existing,
                    previousSidecarPath = previous.takeUnless { sameFile(it, existing) }.orEmpty(),
                    engineId = timed?.engineId ?: Transcript.EXISTING_TEXT, alignmentJson = timed?.metadataJson().orEmpty(), fileError = ""))
                dao.deleteTokens(id)
                if (timed != null) dao.insertTokens(timed.tokens.rows(id))
            }
            return
        }
        val ownsExisting = existing != null && sameFile(existing, transcript.sidecarPath)
        if (ownsExisting && transcript.fileError.isEmpty() && transcript.previousSidecarPath.isEmpty()) {
            // The same document can be reached through overlapping Android folder grants.
            if (existing != transcript.sidecarPath) dao.update(transcript.copy(sidecarPath = existing!!))
            return
        }
        if (existing != null && !ownsExisting && !sameFile(existing, replaceExisting.orEmpty())) throw TranscriptFileConflict(name, existing)
        val timedDocument = if (suffix == TimedTranscript.EXTENSION) readTimed(id)
            ?: cachedDocument(transcript) else null
        val text = timedDocument?.text ?: read(id)
        val target = existing ?: if (external) storage.create(directory, if (suffix == TimedTranscript.EXTENSION) "application/json" else "text/plain", name) else File(directory, name).absolutePath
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
                alignmentJson = timedDocument?.metadataJson() ?: transcript.alignmentJson))
            if (timedDocument != null) {
                dao.deleteTokens(id)
                dao.insertTokens(timedDocument.tokens.rows(id))
            }
        }
    }

    data class Rename(val oldName: String, val newPath: String)
    fun renameBeforeAudio(id: Long, newName: String): Rename? {
        if (dao.get(id)?.state != Transcript.DONE) return null
        ensure(id)
        val transcript = requireNotNull(dao.get(id))
        val old = transcript.sidecarPath
        val oldName = if (isDocumentPath(old)) storage.stat(old).name else File(old).name
        val suffix = if (oldName.endsWith(TimedTranscript.EXTENSION, true)) TimedTranscript.EXTENSION else ".txt"
        if (isDocumentPath(old)) {
            val entry = requireNotNull(database.libraryDao().get(id))
            require(storage.children(entry.folderUri).none { it.name == "$newName$suffix" && !sameFile(it.uri, old) })
        }
        val renamed = renamePath(old, "$newName$suffix")
        dao.update(transcript.copy(sidecarPath = renamed))
        return Rename(oldName, renamed)
    }

    fun rollbackRename(id: Long, rename: Rename?) {
        if (rename == null) return
        val restored = renamePath(rename.newPath, rename.oldName)
        dao.get(id)?.let { dao.update(it.copy(sidecarPath = restored)) }
    }

    private fun renamePath(path: String, name: String): String = if (isDocumentPath(path)) storage.rename(path, name) else {
        val old = File(path)
        val target = File(old.parentFile, name)
        if (target.absolutePath != old.absolutePath) { require(!target.exists()); check(old.renameTo(target)) }
        target.absolutePath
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

    private fun matchingFile(audioName: String, children: List<LibraryDocument>, suffix: String): LibraryDocument? {
        val name = audioName.substringBeforeLast('.', audioName) + suffix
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
