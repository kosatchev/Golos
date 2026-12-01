package com.dimowner.audiorecorder.v2.editing

import com.dimowner.audiorecorder.v2.data.RecordFailure
import com.dimowner.audiorecorder.v2.data.RecordOperationRejected
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.library.*
import com.dimowner.audiorecorder.v2.transcription.TimedTranscript
import com.dimowner.audiorecorder.v2.transcription.TranscriptFiles
import java.io.File
import java.util.UUID

/** The logical name and durable promotion intents commit before either filesystem rename. */
internal class LibraryRenames(private val db: AppDatabase, private val storage: SafStorage,
    private val documents: TranscriptFiles, private val journal: EditJournalStore) {
    fun rename(id: Long, name: String): Boolean {
        journal.recover()
        // Older versions accepted character counts that exceeded the filesystem's byte limit.
        // Release only those impossible rename intents, after proving their sources still exist.
        journal.releaseInvalidRename(id)
        if (journal.hasPendingPromotion(id)) throw RecordOperationRejected(RecordFailure.BUSY)
        val record = db.recordDao().getRecordById(id) ?: return false
        if (record.name == name) return true
        val entry = db.libraryDao().get(id)
        if (entry != null && entry.sourcePath.isNotEmpty() && entry.state != LibraryEntry.WAITING)
            throw RecordOperationRejected(RecordFailure.BUSY)
        val plans = mutableListOf<LibraryEdits.Promotion>()
        val parent = if (isDocumentPath(record.path)) requireNotNull(entry).folderUri else requireNotNull(File(record.path).parent)
        val audioName = if (isDocumentPath(record.path)) storage.stat(record.path).name else File(record.path).name
        // A legacy audio basename may fit while its .golos name cannot. Move the existing
        // document with the audio instead of attempting an impossible intermediate save.
        if (TimedTranscript.fileName(audioName).toByteArray(Charsets.UTF_8).size <= 255) documents.ensure(id)
        fun plan(path: String, directory: String, target: String, document: Boolean) {
            val children = journal.children(directory)
            val source = children.firstOrNull { SafStorage.identity(it.uri) == SafStorage.identity(path) }
                ?: throw java.io.FileNotFoundException(path)
            if (source.name == target) return
            if (children.any { it.name.equals(target, true) && SafStorage.identity(it.uri) != SafStorage.identity(path) })
                throw RecordOperationRejected(RecordFailure.NAME_CONFLICT)
            plans += LibraryEdits.Promotion(id, directory, path, target, storage.digest(path), document)
        }
        plan(record.path, parent, "$name.${audioName.substringAfterLast('.')}", false)
        db.transcriptDao().get(id)?.sidecarPath?.takeIf(String::isNotEmpty)?.let { path ->
            val oldName = if (isDocumentPath(path)) storage.stat(path).name else File(path).name
            val target = if (TimedTranscript.isDocumentName(oldName)) TimedTranscript.fileName("$name.${audioName.substringAfterLast('.')}") else "$name.txt"
            plan(path, if (isDocumentPath(path)) parent else requireNotNull(File(path).parent), target, true)
        }
        val job = LibraryEdits.Journal(UUID.randomUUID().toString(), committed = true, promotions = plans)
        db.runInTransaction {
            check(db.recordDao().updateLocationAndName(id, record.path, name) == 1)
            journal.save(job)
        }
        journal.recover()
        return true
    }
}
