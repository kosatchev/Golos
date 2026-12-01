package com.dimowner.audiorecorder.v2.editing

import androidx.core.net.toUri
import android.content.Context
import android.provider.DocumentsContract
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.library.*
import com.google.gson.Gson
import java.io.File
import java.io.IOException
import java.security.MessageDigest

import com.dimowner.audiorecorder.v2.editing.LibraryEdits.Journal
import com.dimowner.audiorecorder.v2.editing.LibraryEdits.Reservation
import com.dimowner.audiorecorder.v2.editing.LibraryEdits.Promotion

/** Durable staging and recovery. Caller holds the library mutation lock throughout. */
internal class EditJournalStore(private val context: Context, private val db: AppDatabase,
    private val storage: SafStorage) {
    private val gson = Gson()
    private val dao get() = db.editDao()
    val workRoot get() = File(context.cacheDir, "audio-edits")
    private val archiveCleanup = OriginalArchiveCleanup(db, storage, ::children)
    fun save(job: Journal) = dao.save(EditJob(job.id, gson.toJson(job)))
    fun children(parent: String) = if (isDocumentPath(parent)) storage.children(parent) else
        File(parent).listFiles()?.map { LibraryDocument(it.path, it.name, if (it.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "", it.length(), it.lastModified()) }
            ?: throw IOException("Directory unavailable")

    fun reserve(job: Journal, parent: String, name: String, mime: String): String {
        require(children(parent).none { it.name == name })
        val item = Reservation(parent, name); job.created += item; save(job)
        val path = if (isDocumentPath(parent)) storage.create(parent, mime, name) else File(parent, name).let {
            kotlin.check(if (mime == DocumentsContract.Document.MIME_TYPE_DIR) it.mkdir() else it.createNewFile()); it.path
        }
        item.path = path; save(job)
        return path
    }

    private fun output(path: String) = if (isDocumentPath(path)) context.contentResolver.openOutputStream(path.toUri(), "wt")
        ?: throw IOException("Write unavailable") else File(path).outputStream()

    fun nameOutput(job: Journal, path: String, name: String, hash: String): String {
        val reserved = job.created.single { it.path == path }
        if (children(reserved.parent).any { it.name.equals(name, ignoreCase = true) }) throw AudioSplitNameConflict(name)
        // Persist the rename intent and verified payload before a provider can change the URI.
        reserved.finalName = name; reserved.sha256 = hash; save(job)
        val renamed = if (isDocumentPath(path)) storage.rename(path, name) else {
            java.nio.file.Files.move(File(path).toPath(), File(reserved.parent, name).toPath()).toString()
        }
        reserved.path = renamed; save(job)
        val actual = if (isDocumentPath(renamed)) storage.stat(renamed).name else File(renamed).name
        require(actual == name) { "Document provider changed the requested file name" }
        return renamed
    }
    fun copy(source: String, target: String, check: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        storage.input(source).use { input -> output(target).use { out ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                check(); val n = input.read(buffer); if (n < 0) break
                digest.update(buffer, 0, n); out.write(buffer, 0, n)
            }
            out.flush(); if (!isDocumentPath(target) && out is java.io.FileOutputStream) out.fd.sync()
        } }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        require(hash == storage.digest(target, check)) { "Copy verification failed" }
        return hash
    }
    fun publish(source: File, target: String, check: () -> Unit): String {
        check()
        // A same-filesystem rename publishes the existing inode without another audio copy.
        if (!isDocumentPath(target)) {
            java.io.RandomAccessFile(source, "rw").use { it.fd.sync() }
            check()
            if (source.renameTo(File(target))) return storage.digest(target, check)
        }
        return copy(source.path, target, check)
    }
    private fun delete(path: String) {
        if (isDocumentPath(path)) {
            try {
                // A provider may recursively delete directories. Retain any unexpected contents.
                if (storage.stat(path).isDirectory) kotlin.check(children(path).isEmpty())
                kotlin.check(storage.delete(path))
            } catch (_: java.io.FileNotFoundException) {}
        } else File(path).let { if (it.exists()) kotlin.check(it.delete()) }
    }

    /** Before commit remove partial new files; after commit finish removal of replaced files. */
    fun recover() {
        for (row in dao.jobs()) {
            try {
                val job = gson.fromJson(row.payload, Journal::class.java)
                if (job.committed) {
                    prepareOriginalCleanup(job)
                    while (job.retire.isNotEmpty()) {
                    val path = job.retire.first()
                    val expected = job.retireHashes[path]
                    if (expected != null && (isDocumentPath(path) || File(path).exists())) {
                        val actual = try { storage.digest(path) } catch (_: java.io.FileNotFoundException) { null }
                        if (actual != null && actual != expected) throw IOException("Replaced source changed; retained")
                    }
                    delete(path)
                    job.retire.removeAll { it == path }; save(job)
                    }
                    job.promotions.orEmpty().filterNot { it.done }.forEach { promote(job, it) }
                    job.emptyDirectories.orEmpty().forEach { directory ->
                        // Do not remove unrelated files added to an archive directory by its owner.
                        if (!isDocumentPath(directory) && !File(directory).exists()) return@forEach
                        val contents = try { children(directory) } catch (_: java.io.FileNotFoundException) { emptyList() }
                        if (contents.isEmpty()) delete(directory)
                    }
                }
                else job.created.asReversed().forEach { reserved ->
                    val documents = rollbackChildren(job, reserved.parent)
                    val path = documents.firstOrNull { SafStorage.identity(it.uri) == SafStorage.identity(reserved.path) }?.uri
                        ?: if (!reserved.finalName.isNullOrEmpty()) {
                            documents.firstOrNull { it.name == reserved.finalName && storage.digest(it.uri) == reserved.sha256 }?.uri.orEmpty()
                        } else documents.firstOrNull { it.name == reserved.name }?.uri.orEmpty()
                    if (path.isNotEmpty()) delete(path)
                }
                dao.deleteJob(row.id)
            } catch (failure: Exception) { timber.log.Timber.w(failure, "Edit recovery deferred; originals retained") }
        }
        // Recovery runs under the library mutation lock, before clipping or after it has
        // completed. These disposable snapshots are never needed to restore the journal.
        // Also removes orphaned directories from a kill between mkdir and journal creation.
        workRoot.listFiles().orEmpty().forEach { work ->
            if (!work.deleteRecursively()) timber.log.Timber.w("Audio edit working-copy cleanup deferred")
        }
    }

    /** Prove a reserved parent was removed by listing its own parent. An unavailable tree
     * or a directory still present under its reserved name must retain the journal. */
    private fun rollbackChildren(job: Journal, parent: String, visited: Set<String> = emptySet()): List<LibraryDocument> {
        val identity = SafStorage.identity(parent)
        check(identity !in visited)
        return try { children(parent) } catch (failure: IOException) {
            val missing = if (isDocumentPath(parent)) failure is java.io.FileNotFoundException
                else java.nio.file.Files.notExists(File(parent).toPath())
            if (!missing) throw failure
            val owner = job.created.singleOrNull { it.path.isNotEmpty() && SafStorage.identity(it.path) == identity }
                ?: throw failure
            val siblings = rollbackChildren(job, owner.parent, visited + identity)
            if (siblings.any { SafStorage.identity(it.uri) == identity || it.name == owner.name || it.name == owner.finalName })
                throw failure
            emptyList()
        }
    }

    /** The committed replacement is already readable under its staging name. Complete both renames
     * after retiring old files; every step is idempotent even if a SAF rename changes the URI. */
    private fun promote(job: Journal, item: Promotion) {
        val current = if (item.document) db.transcriptDao().get(item.recordId)?.sidecarPath
            else db.recordDao().getRecordById(item.recordId)?.path
        if (current == null || SafStorage.identity(current) != SafStorage.identity(item.from)) {
            // A later explicit rename, deletion or edit supersedes this pending rename.
            item.done = true; save(job); return
        }
        val entries = children(item.parent)
        val staged = entries.firstOrNull { SafStorage.identity(it.uri) == SafStorage.identity(item.from) }
        val final = entries.firstOrNull { it.name == item.name }
        val destination = if (final != null) {
            require(staged == null || SafStorage.identity(staged.uri) == SafStorage.identity(final.uri)) {
                "Output name occupied by another file"
            }
            require(storage.digest(final.uri) == item.hash) { "Output name occupied by another file" }
            final.uri
        } else {
            val source = requireNotNull(staged) { "Saved output unavailable" }
            require(storage.digest(source.uri) == item.hash)
            if (isDocumentPath(source.uri)) storage.rename(source.uri, item.name) else {
                java.nio.file.Files.move(File(source.uri).toPath(), File(item.parent, item.name).toPath()).toString()
            }
        }
        require((if (isDocumentPath(destination)) storage.stat(destination).name else File(destination).name) == item.name)
        db.runInTransaction {
            if (item.document) {
                val text = requireNotNull(db.transcriptDao().get(item.recordId))
                db.transcriptDao().fileState(item.recordId, destination, text.previousSidecarPath, text.fileError)
            } else {
                val record = requireNotNull(db.recordDao().getRecordById(item.recordId))
                db.recordDao().updateRecord(record.copy(path = destination))
                db.libraryDao().get(item.recordId)?.let { entry -> db.libraryDao().save(
                    if (entry.state == LibraryEntry.READY) entry.copy(documentUri = destination, targetName = item.name)
                    else entry.copy(sourcePath = destination)) }
            }
            item.done = true; save(job)
        }
    }

    fun pendingPaths(): Set<String> = dao.jobs().flatMap { row ->
        runCatching {
            val job = gson.fromJson(row.payload, Journal::class.java)
            val promotions = job.promotions.orEmpty().filterNot { it.done }.flatMap { item ->
                listOf(item.from) + runCatching { children(item.parent).filter { it.name == item.name }.map { it.uri } }.getOrDefault(emptyList())
            }
            (if (job.committed) job.retire else job.created.map { it.path }.filter(String::isNotEmpty)) + promotions
        }.getOrDefault(emptyList())
    }.map(SafStorage::identity).toSet()

    fun hasPendingPromotion(id: Long): Boolean = dao.jobs().any { row ->
        gson.fromJson(row.payload, Journal::class.java).promotions.orEmpty().any { it.recordId == id && !it.done }
    }

    /** Permit correcting an oversized name from an older release without discarding edit work. */
    fun releaseInvalidRename(id: Long) {
        for (row in dao.jobs()) {
            val job = gson.fromJson(row.payload, Journal::class.java)
            val promotions = job.promotions.orEmpty()
            if (!job.committed || job.created.isNotEmpty() || job.retire.isNotEmpty() ||
                job.original != null || !job.emptyDirectories.isNullOrEmpty() ||
                promotions.isEmpty() || promotions.any { it.recordId != id }) continue
            val pending = promotions.filterNot { it.done }
            if (pending.none { it.name.toByteArray(Charsets.UTF_8).size > 255 }) continue
            val sourcesIntact = pending.all { item ->
                val current = if (item.document) db.transcriptDao().get(id)?.sidecarPath
                    else db.recordDao().getRecordById(id)?.path
                current != null && SafStorage.identity(current) == SafStorage.identity(item.from) &&
                    children(item.parent).any { SafStorage.identity(it.uri) == SafStorage.identity(current) } &&
                    storage.digest(current) == item.hash
            }
            if (sourcesIntact) dao.deleteJob(row.id)
        }
    }


    private fun prepareOriginalCleanup(job: Journal) {
        val origin = job.original ?: return
        archiveCleanup.plan(origin)?.let { plan ->
            plan.hashes.forEach { (path, hash) -> job.retire += path; job.retireHashes[path] = hash }
            job.emptyDirectories = mutableListOf(plan.directory)
        }
        job.original = null
        save(job) // Persist every cleanup path before deleting anything.
    }
}
