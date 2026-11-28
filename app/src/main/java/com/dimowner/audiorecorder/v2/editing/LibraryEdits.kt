package com.dimowner.audiorecorder.v2.editing

import androidx.core.net.toUri
import android.content.Context
import android.provider.DocumentsContract
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.library.*
import com.dimowner.audiorecorder.v2.transcription.Transcript
import com.dimowner.audiorecorder.v2.transcription.rows
import com.dimowner.audiorecorder.v2.transcription.TranscriptFiles
import com.dimowner.audiorecorder.v2.transcription.TimedTranscript
import com.dimowner.audiorecorder.v2.transcription.AudioBookmark
import com.dimowner.audiorecorder.v2.transcription.onTimeline
import com.dimowner.audiorecorder.v2.transcription.edited
import com.google.gson.Gson
import java.io.File
import java.io.IOException
import java.util.UUID
import java.security.MessageDigest
import com.dimowner.audiorecorder.v2.audio.writeCommentTag

const val ORIGINALS_DIRECTORY = ".audiorecorder-originals"
class AudioSplitNameConflict(val fileName: String) : IOException("Split output name already exists")

/** Random staging files and verified final renames are journaled under the library mutation lock. */
class LibraryEdits(private val context: Context, private val db: AppDatabase, private val storage: SafStorage) {
    private val gson = Gson()
    private val dao get() = db.editDao()
    private val workRoot get() = File(context.cacheDir, "audio-edits")
    data class Reservation(val parent: String, val name: String, var path: String = "",
        var finalName: String? = null, var sha256: String? = null)
    data class Promotion(val recordId: Long, val parent: String, val from: String, val name: String, val hash: String,
        val document: Boolean, var done: Boolean = false)
    data class Journal(val id: String, var committed: Boolean = false,
        val created: MutableList<Reservation> = mutableListOf(), val retire: MutableList<String> = mutableListOf(),
        val retireHashes: MutableMap<String, String> = mutableMapOf(), var promotions: MutableList<Promotion>? = null,
        var original: EditOrigin? = null, var emptyDirectories: MutableList<String>? = null)
    private fun save(job: Journal) = dao.save(EditJob(job.id, gson.toJson(job)))
    private fun children(parent: String) = if (isDocumentPath(parent)) storage.children(parent) else
        File(parent).listFiles()?.map { LibraryDocument(it.path, it.name, if (it.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "", it.length(), it.lastModified()) }
            ?: throw IOException("Directory unavailable")

    private fun reserve(job: Journal, parent: String, name: String, mime: String): String {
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

    private fun nameOutput(job: Journal, path: String, name: String, hash: String): String {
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
    private fun copy(source: String, target: String, check: () -> Unit): String {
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
    private fun publish(source: File, target: String, check: () -> Unit): String {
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
            try { kotlin.check(storage.delete(path)) } catch (_: java.io.FileNotFoundException) {}
        } else File(path).let { if (it.exists()) kotlin.check(if (it.isDirectory) it.deleteRecursively() else it.delete()) }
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
                    val documents = children(reserved.parent)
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
            if (job.committed) job.retire else job.created.map { it.path }.filter(String::isNotEmpty)
        }.getOrDefault(emptyList())
    }.map(SafStorage::identity).toSet()

    /** Retain a shared original until its last split branch is permanently deleted. */
    fun deleteRecord(id: Long, removeFiles: () -> Boolean): Boolean {
        val origin = dao.origin(id)?.takeUnless { original -> dao.origins().any {
            it.recordId != id && SafStorage.identity(it.audio) == SafStorage.identity(original.audio)
        } }
        val job = origin?.let { Journal(UUID.randomUUID().toString(), original = it).also(::save) }
        try {
            if (!removeFiles()) return false
            db.runInTransaction {
                db.recordDao().deleteRecordById(id)
                job?.let { it.committed = true; save(it) }
            }
        } finally {
            if (job != null && !job.committed) dao.deleteJob(job.id)
        }
        recover()
        return true
    }

    private fun prepareOriginalCleanup(job: Journal) {
        val origin = job.original ?: return
        if (dao.origins().any { SafStorage.identity(it.audio) == SafStorage.identity(origin.audio) }) {
            job.original = null; save(job); return
        }
        val directory = if (!isDocumentPath(origin.audio)) {
            val folder = requireNotNull(File(origin.audio).parentFile)
            require(folder.parentFile?.name == ORIGINALS_DIRECTORY)
            folder.path
        } else {
            val root = storage.rootDocument(origin.audio)
            val archive = children(root).firstOrNull { it.name == ORIGINALS_DIRECTORY && it.isDirectory }
                ?: throw IOException("Original archive unavailable")
            children(archive.uri).firstOrNull { folder -> folder.isDirectory && children(folder.uri).any {
                SafStorage.identity(it.uri) in setOf(SafStorage.identity(origin.audio), SafStorage.identity(origin.text))
            } }?.uri ?: throw IOException("Original directory unavailable")
        }
        val contents = children(directory)
        val metadata = contents.firstOrNull { it.name == "metadata.json" }
        val paths = listOf(origin.audio, origin.text).filter(String::isNotEmpty) + listOfNotNull(metadata?.uri)
        for (path in paths) {
            val hash = try { storage.digest(path) } catch (_: java.io.FileNotFoundException) { continue }
            if (path == metadata?.uri) require(hash == MessageDigest.getInstance("SHA-256")
                .digest(origin.metadata.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) })
            job.retire += path
            job.retireHashes[path] = hash
        }
        job.emptyDirectories = mutableListOf(directory)
        job.original = null
        save(job) // Resolve the directory and persist every cleanup path before deleting anything.
    }

    /** Publish audio tags and their matching document through the same recoverable edit journal. */
    fun updateDescription(id: Long, description: String, writeToFile: Boolean): Boolean {
        recover()
        val record = requireNotNull(db.recordDao().getRecordById(id))
        require(!isDocumentPath(record.path) && record.duration > 0)
        val files = TranscriptFiles(context, db)
        files.discover(id, File(record.path).name, children(requireNotNull(File(record.path).parent)))
        val before = db.transcriptDao().get(id)
        require(before?.state !in listOf(Transcript.RUNNING, Transcript.QUEUED)) { "Wait for recognition to finish" }
        val documentHashes = listOfNotNull(before?.sidecarPath, before?.previousSidecarPath)
            .filter(String::isNotEmpty).associateWith { storage.digest(it) }
        val document = files.readDocument(id)
        require(before?.alignmentJson.isNullOrBlank() && db.bookmarkDao().get(id).isEmpty() || document != null) { "Document does not match this audio" }
        val documentName = TimedTranscript.fileName(File(record.path).name)
        if (document != null) children(requireNotNull(File(record.path).parent)).firstOrNull {
            it.name == documentName && it.uri !in documentHashes
        }?.let { throw com.dimowner.audiorecorder.v2.transcription.TranscriptFileConflict(documentName, it.uri) }
        val job = Journal(UUID.randomUUID().toString())
        val work = File(workRoot, job.id).apply { kotlin.check(mkdirs()) }
        save(job)
        try {
            val source = File(record.path)
            val prepared = File(work, source.name)
            val sourceHash = copy(record.path, prepared.path) {}
            kotlin.check(prepared.writeCommentTag(if (writeToFile) description else "")) { "Could not write audio comment" }
            val parent = requireNotNull(source.parent)
            val target = reserve(job, parent, ".golos-${job.id}.${source.extension}", "application/octet-stream")
            val size = prepared.length()
            val hash = publish(prepared, target) {}
            val updatedDocument = document?.copy(sourceHash = hash)
            val sidecar = updatedDocument?.let {
                val local = File(work, "document.golos").apply { writeText(it.encode(), Charsets.UTF_8) }
                reserve(job, parent, TimedTranscript.fileName(File(target).name), TimedTranscript.MIME_TYPE).also { path ->
                    val documentHash = copy(local.path, path) {}
                    job.promotions = mutableListOf(Promotion(id, parent, path, TimedTranscript.fileName(source.name), documentHash, true))
                }
            }
            require(storage.digest(record.path) == sourceHash) { "Audio changed while updating its comment" }
            documentHashes.forEach { (path, expected) -> require(storage.digest(path) == expected) { "Document changed while updating its audio" } }
            job.retire += record.path; job.retireHashes[record.path] = sourceHash
            if (sidecar != null) before?.sidecarPath?.takeIf(String::isNotEmpty)?.let {
                job.retire += it; job.retireHashes[it] = documentHashes.getValue(it)
            }
            if (job.promotions == null) job.promotions = mutableListOf()
            job.promotions!!.add(0, Promotion(id, parent, target, source.name, hash, false))
            save(job)
            db.runInTransaction {
                val current = requireNotNull(db.recordDao().getRecordById(id))
                val text = db.transcriptDao().get(id)
                require(text?.state !in listOf(Transcript.RUNNING, Transcript.QUEUED)) { "Wait for recognition to finish" }
                kotlin.check(db.recordDao().updateRecord(current.copy(path = target, size = size, description = description)) == 1)
                db.libraryDao().get(id)?.let { entry ->
                    require(entry.state == LibraryEntry.WAITING)
                    db.libraryDao().save(entry.copy(sourcePath = target))
                }
                if (text != null && updatedDocument != null) {
                    db.transcriptDao().update(text.copy(sourceHash = hash, alignmentJson = updatedDocument.metadataJson(),
                        sidecarPath = requireNotNull(sidecar), previousSidecarPath = "", fileError = ""))
                    db.transcriptDao().deleteTokens(id)
                    db.transcriptDao().insertTokens(updatedDocument.tokens.rows(id))
                    db.bookmarkDao().replace(id, updatedDocument.bookmarks)
                }
                job.committed = true; save(job)
            }
            recover()
            return true
        } catch (failure: Exception) { recover(); throw failure
        } finally { work.deleteRecursively() }
    }

    fun apply(id: Long, at: Long, action: AudioEditAction, end: Long? = null,
        beforeCommit: () -> Unit = {}, splitNames: List<String>? = null, sourceStart: Long = 0, segments: String? = null, output: AudioEditOutput = AudioEditOutput.AUTO, check: () -> Unit): List<Long> {
        check(); recover(); check()
        val record = requireNotNull(db.recordDao().getRecordById(id))
        require(!record.isMovedToRecycle && record.duration > 0)
        require(dao.jobs().none { row ->
            val pending = gson.fromJson(row.payload, Journal::class.java)
            pending.committed && (pending.promotions.orEmpty().any { it.recordId == id && !it.done } ||
                pending.created.any { SafStorage.identity(it.path) == SafStorage.identity(record.path) })
        }) { "Wait for the previous save to finish" }
        val timeline = segments?.let { AudioSegments.decode(it, record.duration) }
        require(timeline == null || action == AudioEditAction.KEEP_RANGE || action == AudioEditAction.SPLIT)
        val workingDuration = timeline?.timelineDuration ?: record.duration
        if (action != AudioEditAction.RESTORE) editRanges(action, at, workingDuration, end ?: workingDuration, sourceStart)
        val entry = db.libraryDao().get(id)
        require(entry == null || entry.state == LibraryEntry.READY && entry.sourcePath.isEmpty()) { "Wait for transfer to complete" }
        val external = isDocumentPath(record.path)
        val parent = if (external) requireNotNull(entry).folderUri else File(record.path).parent!!
        if (splitNames != null) {
            require(action == AudioEditAction.SPLIT && splitNames.size == 2)
            require(splitNames.all { SafStorage.validName(it) && it.toByteArray(Charsets.UTF_8).size <= 240 } &&
                !splitNames[0].equals(splitNames[1], ignoreCase = true))
            val existing = children(parent)
            val destinations = splitNames + splitNames.flatMap { name ->
                listOf(name.substringBeforeLast('.') + ".txt", TimedTranscript.fileName(name))
            }
            destinations.firstOrNull { name -> existing.any { it.name.equals(name, ignoreCase = true) } }
                ?.let { throw AudioSplitNameConflict(it) }
        }
        val audioName = if (external) storage.stat(record.path).name else File(record.path).name
        if (db.transcriptDao().get(id) == null) TranscriptFiles(context, db).discover(id, audioName, children(parent))
        val currentText = db.transcriptDao().get(id)
        val currentDocument = TranscriptFiles(context, db).readDocument(id)
        if (action != AudioEditAction.RESTORE && (currentText?.alignmentJson?.isNotBlank() == true || db.bookmarkDao().get(id).isNotEmpty()))
            require(currentDocument != null) { "Document does not match this audio" }
        val root = if (external) storage.rootDocument(requireNotNull(entry).rootUri) else parent
        val job = Journal(UUID.randomUUID().toString())
        val work = File(workRoot, job.id).apply { kotlin.check(mkdirs()) }
        save(job)
        try {
            val textHashes = listOfNotNull(currentText?.sidecarPath, currentText?.previousSidecarPath)
                .filter(String::isNotEmpty).distinct().mapNotNull { path ->
                    try { path to storage.digest(path, check) } catch (_: IOException) { null }
                }.toMap()
            var origin = dao.origin(id)
            var archivedHash: String? = null
            val newlyArchived = origin == null
            if (origin == null && action != AudioEditAction.RESTORE) {
                val archive = children(root).firstOrNull { it.name == ORIGINALS_DIRECTORY }?.also { require(it.isDirectory) }?.uri
                    ?: if (external) storage.create(root, DocumentsContract.Document.MIME_TYPE_DIR, ORIGINALS_DIRECTORY)
                    else File(root, ORIGINALS_DIRECTORY).apply { kotlin.check(mkdir()) }.path
                val folder = reserve(job, archive, job.id, DocumentsContract.Document.MIME_TYPE_DIR)
                val original = reserve(job, folder, "original.${record.format}", "application/octet-stream")
                if (external) {
                    val localSource = File(work, "source.${record.format}")
                    val expected = copy(record.path, localSource.path, check)
                    archivedHash = copy(localSource.path, original, check)
                    require(archivedHash == expected) { "Archive verification failed" }
                } else archivedHash = copy(record.path, original, check)
                val transcript = db.transcriptDao().get(id)
                val sourceBookmarks = db.bookmarkDao().get(id).map { it.bookmark() }
                val text = if (currentDocument != null || transcript?.state in listOf(Transcript.DONE, Transcript.DOCUMENT) || sourceBookmarks.isNotEmpty()) {
                    val timed = currentDocument ?: if (sourceBookmarks.isNotEmpty()) TimedTranscript(text = "", sourceHash = requireNotNull(archivedHash), durationMs = record.duration,
                            engineId = "", completedSamples = 0, tokens = emptyList(), bookmarks = sourceBookmarks) else null
                    val name = if (timed != null) TimedTranscript.fileName("original.${record.format}") else "original.txt"
                    val local = File(work, name).apply { writeText(timed?.encode() ?: TranscriptFiles(context, db).read(id), Charsets.UTF_8) }
                    reserve(job, folder, name, if (timed != null) TimedTranscript.MIME_TYPE else "text/plain").also { copy(local.path, it, check) }
                } else ""
                val metadata = gson.toJson(record)
                val local = File(work, "metadata.json").apply { writeText(metadata) }
                copy(local.path, reserve(job, folder, "metadata.json", "application/json"), check)
                origin = EditOrigin(id, original, text, metadata)
            }
            val original = requireNotNull(origin) { "Original unavailable" }
            val sourceRecord = if (action == AudioEditAction.RESTORE) gson.fromJson(original.metadata, RecordEntity::class.java) else record
            val sourcePath = if (action == AudioEditAction.RESTORE) original.audio else record.path
            val snapshot: File
            val sourceHash: String
            if (newlyArchived) {
                snapshot = if (external) File(work, "source.${sourceRecord.format}") else File(original.audio)
                sourceHash = requireNotNull(archivedHash)
            } else {
                snapshot = File(work, "source.${sourceRecord.format}")
                sourceHash = copy(sourcePath, snapshot.path, check)
            }
            if (action != AudioEditAction.RESTORE && currentDocument != null) require(currentDocument.sourceHash == sourceHash) { "Audio changed while preparing its document" }
            val replacedHash = if (action == AudioEditAction.RESTORE) storage.digest(record.path, check) else sourceHash
            val outputHashes = mutableMapOf<String, String>()
            val ranges = editRanges(action, if (action == AudioEditAction.RESTORE) 0 else at,
                if (action == AudioEditAction.RESTORE) sourceRecord.duration else workingDuration,
                end ?: workingDuration, sourceStart)
            val pcmSource by lazy {
                val directory = File(work, "pcm").apply { kotlin.check(mkdir()) }
                AudioFileEditor().pcm(snapshot, directory, sourceRecord.duration, check)
            }
            val restoredText = if (action == AudioEditAction.RESTORE && original.text.isNotEmpty())
                storage.input(original.text).bufferedReader(Charsets.UTF_8).use { it.readText() } else null
            val restoredTimed = if (restoredText != null && TimedTranscript.isDocumentName(if (isDocumentPath(original.text)) storage.stat(original.text).name else File(original.text).name))
                com.dimowner.audiorecorder.v2.transcription.TimedTranscript.decode(restoredText) else null
            val sourceDocument = if (action == AudioEditAction.RESTORE) restoredTimed else currentDocument
                ?: currentText?.takeIf { it.state == Transcript.DONE && it.alignmentJson.isBlank() }?.let { TimedTranscript(text = TranscriptFiles(context, db).read(id),
                    sourceHash = sourceHash, durationMs = sourceRecord.duration, engineId = Transcript.EXISTING_TEXT,
                    completedSamples = 0, tokens = emptyList(), bookmarks = db.bookmarkDao().get(id).map { it.bookmark() }) }
            val sourceBookmarks = sourceDocument?.bookmarks ?: db.bookmarkDao().get(id).map { it.bookmark() }
            val packetCapable by lazy { AudioEncoding.inspect(context, snapshot.path)?.packetSilence == true }
            val outputDocuments = mutableMapOf<String, Pair<TimedTranscript, String>>()
            val documentHashes = mutableMapOf<String, String>()
            val desiredNames = mutableMapOf<String, String>()
            val oldAudioName = if (external) storage.stat(record.path).name else File(record.path).name
            val prepared = ranges.mapIndexed { index, range ->
                val directory = File(work, index.toString()).apply { kotlin.check(mkdir()) }
                val outputSegments = timeline?.slice(range.start, range.end) ?: listOf(AudioSegment(range.start, range.end))
                val packetEdit = if (action != AudioEditAction.RESTORE && output != AudioEditOutput.WAV &&
                    outputSegments.canCopyPackets && sourceRecord.format.lowercase() in setOf("m4a", "mp4", "aac", "3gp", "3gpp", "amr", "awb") && packetCapable)
                    PacketAudioEdits.render(snapshot, directory, outputSegments, sourceRecord.duration, check) else null
                val rendered = if (action != AudioEditAction.RESTORE && packetEdit == null &&
                    (outputSegments.needsPcm || output != AudioEditOutput.AUTO || splitNames?.all { it.endsWith(".wav", true) } == true && sourceRecord.format != "wav"))
                    PcmEdits.render(pcmSource, File(directory, "clip.wav"), outputSegments, check) else null
                val clipped = if (action == AudioEditAction.RESTORE) EditedAudio(snapshot, sourceRecord.duration, sourceRecord.sampleRate, sourceRecord.channelCount, sourceRecord.bitrate)
                    else if (packetEdit != null) packetEdit.audio
                    else if (rendered != null && output == AudioEditOutput.ORIGINAL && sourceRecord.format.lowercase() != "wav") {
                        val profile = requireNotNull(AudioEncoding.inspect(context, snapshot.path)) { "Original audio encoder unavailable" }
                        AudioEncoding.encode(rendered.audio.file, File(directory, "encoded.${profile.extension}"), profile, check)
                    } else rendered?.audio ?: AudioFileEditor().cut(snapshot, directory, outputSegments.first().start, outputSegments.last().end, check)
                val title = if (splitNames != null) splitNames[index].substringBeforeLast('.')
                    else if (action == AudioEditAction.SPLIT) "${record.name} — ${index + 1}" else if (action == AudioEditAction.RESTORE)
                    sourceRecord.name else record.name
                val extension = clipped.file.extension
                val desiredName = if (action != AudioEditAction.SPLIT) oldAudioName.substringBeforeLast('.') + ".$extension" else null
                if (desiredName != null) {
                    children(parent).firstOrNull { it.name.equals(desiredName, true) && SafStorage.identity(it.uri) != SafStorage.identity(record.path) }
                        ?.let { throw AudioSplitNameConflict(it.name) }
                    val documentName = TimedTranscript.fileName(desiredName)
                    children(parent).firstOrNull { it.name.equals(documentName, true) && it.uri !in textHashes }
                        ?.let { throw AudioSplitNameConflict(it.name) }
                }
                val safeTitle = title.take(100).replace('/', '_').replace('\\', '_')
                var target = reserve(job, parent, "${safeTitle}_${job.id.take(8)}_${index}.$extension", when (extension) {
                    "wav" -> "audio/wav"; "3gp" -> "audio/3gpp"; "m4a" -> "audio/mp4"; else -> "application/octet-stream"
                })
                val clippedSize = clipped.file.length()
                val outputHash = publish(clipped.file, target, check)
                if (splitNames != null) {
                    require(splitNames[index].endsWith(".$extension", ignoreCase = true)) { "Wrong split output extension" }
                    target = nameOutput(job, target, splitNames[index], outputHash)
                }
                outputHashes[target] = outputHash
                if (desiredName != null) desiredNames[target] = desiredName
                val mapping = outputSegments
                val effectiveMapping = packetEdit?.mapping ?: if (rendered == null && action != AudioEditAction.RESTORE) {
                    val from = clipped.sourceStartUs
                    val until = (from + clipped.duration * 1000).coerceAtMost(sourceRecord.duration * 1000)
                    listOf(AudioSegment(from / 1000, (until + 999) / 1000, sourceStartUs = from, sourceEndUs = until))
                } else mapping
                val bookmarks = if (action == AudioEditAction.RESTORE) restoredTimed?.bookmarks.orEmpty()
                    else sourceBookmarks.onTimeline(effectiveMapping).map { it.copy(timeMs = it.timeMs.coerceAtMost(clipped.duration)) }
                val document = if (action == AudioEditAction.RESTORE) restoredTimed else sourceDocument?.edited(effectiveMapping, outputHash, clipped.duration, check, clipped.timelineOffsetMs) ?: if (bookmarks.isNotEmpty())
                    TimedTranscript(text = "", sourceHash = outputHash, durationMs = clipped.duration,
                        engineId = "", completedSamples = 0, tokens = emptyList(), bookmarks = bookmarks) else null
                if (document != null) {
                    val sidecarName = TimedTranscript.fileName(if (external) storage.stat(target).name else File(target).name)
                    val local = File(directory, "document.json").apply { writeText(document.copy(version = 2).encode(), Charsets.UTF_8) }
                    val sidecar = reserve(job, parent, sidecarName, TimedTranscript.MIME_TYPE)
                    documentHashes[sidecar] = copy(local.path, sidecar, check)
                    outputDocuments[target] = document.copy(version = 2) to sidecar
                }
                val oldAmps = sourceRecord.amps
                val amps = rendered?.amplitudes ?: packetEdit?.amplitudes(oldAmps, sourceRecord.duration) ?: if (oldAmps.isEmpty()) oldAmps else {
                    val first = ((outputSegments.first().start) * oldAmps.size / sourceRecord.duration).toInt().coerceIn(0, oldAmps.size - 1)
                    val last = ((outputSegments.last().end) * oldAmps.size / sourceRecord.duration).toInt().coerceIn(first + 1, oldAmps.size)
                    oldAmps.copyOfRange(first, last)
                }
                sourceRecord.copy(id = if (index == 0) id else 0,
                    name = title, path = target, format = extension, size = clippedSize, duration = clipped.duration,
                    sampleRate = clipped.rate, channelCount = clipped.channels, bitrate = clipped.bitrate,
                    amps = amps, isWaveformProcessed = amps.isNotEmpty(), isMovedToRecycle = false, removed = Long.MAX_VALUE,
                    added = System.currentTimeMillis(), created = if (action == AudioEditAction.RESTORE) sourceRecord.created else record.created)
            }
            require(storage.digest(sourcePath, check) == sourceHash) { "Source changed during edit" }
            if (action == AudioEditAction.RESTORE) require(storage.digest(record.path, check) == replacedHash) { "Replaced audio changed" }
            job.retire += record.path
            job.retireHashes[record.path] = replacedHash
            job.retire += textHashes.keys
            job.retireHashes.putAll(textHashes)
            val targetNames = if (entry != null) prepared.associate { item -> item.path to
                if (external) storage.stat(item.path).name else File(item.path).name } else emptyMap()
            save(job); check()
            val ids = mutableListOf<Long>()
            beforeCommit()
            db.runInTransaction {
                db.transcriptDao().delete(id)
                db.bookmarkDao().delete(id)
                for (item in prepared) {
                    val newId = if (item.id == 0L) db.recordDao().insertRecord(item) else {
                        kotlin.check(db.recordDao().updateRecord(item) == 1); item.id
                    }
                    ids += newId
                    dao.save(original.copy(recordId = newId))
                    if (entry != null) db.libraryDao().save(entry.copy(recordId = newId, documentUri = item.path, sourcePath = "",
                        targetName = targetNames.getValue(item.path),
                        sha256 = outputHashes.getValue(item.path), modified = 0))
                    desiredNames[item.path]?.let { name ->
                        if (job.promotions == null) job.promotions = mutableListOf()
                        job.promotions!!.add(Promotion(newId, parent, item.path, name, outputHashes.getValue(item.path), false))
                        outputDocuments[item.path]?.second?.let { path ->
                            job.promotions!!.add(Promotion(newId, parent, path, TimedTranscript.fileName(name), documentHashes.getValue(path), true))
                        }
                    }
                    val outputDocument = outputDocuments[item.path]
                    if (outputDocument != null) {
                        val (document, sidecar) = outputDocument
                        db.transcriptDao().save(Transcript(newId, state = if (document.hasRecognition) Transcript.DONE else Transcript.DOCUMENT,
                            text = document.text, progress = if (document.hasRecognition) 100 else 0,
                            alignmentJson = document.metadataJson(), sourceHash = document.sourceHash, sidecarPath = sidecar,
                            engineId = document.engineId, audioDurationMs = item.duration))
                        db.transcriptDao().insertTokens(document.tokens.rows(newId))
                        db.bookmarkDao().replace(newId, document.bookmarks)
                    } else if (restoredText != null) {
                        db.transcriptDao().save(Transcript(newId, state = Transcript.DONE, text = restoredText, progress = 100,
                            engineId = Transcript.EXISTING_TEXT, audioDurationMs = sourceRecord.duration))
                    }
                }
                job.committed = true; save(job)
            }
            recover()
            if (action == AudioEditAction.RESTORE) ids.forEach { restoredId ->
                try { TranscriptFiles(context, db).ensure(restoredId) } catch (error: Exception) { TranscriptFiles(context, db).failed(restoredId, error) }
            }
            return ids
        } catch (failure: Exception) {
            recover(); throw failure
        } finally { work.deleteRecursively() }
    }
}
