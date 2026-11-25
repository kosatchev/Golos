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
import com.google.gson.Gson
import java.io.File
import java.io.IOException
import java.util.UUID
import java.security.MessageDigest

const val ORIGINALS_DIRECTORY = ".audiorecorder-originals"
class AudioSplitNameConflict(val fileName: String) : IOException("Split output name already exists")

/** Random staging files and verified final renames are journaled under the library mutation lock. */
class LibraryEdits(private val context: Context, private val db: AppDatabase, private val storage: SafStorage) {
    private val gson = Gson()
    private val dao get() = db.editDao()
    private val workRoot get() = File(context.cacheDir, "audio-edits")
    data class Reservation(val parent: String, val name: String, var path: String = "",
        var finalName: String? = null, var sha256: String? = null)
    data class Journal(val id: String, var committed: Boolean = false,
        val created: MutableList<Reservation> = mutableListOf(), val retire: MutableList<String> = mutableListOf(),
        val retireHashes: MutableMap<String, String> = mutableMapOf())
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
                if (job.committed) job.retire.distinct().forEach { path ->
                    val expected = job.retireHashes[path]
                    if (expected != null && (isDocumentPath(path) || File(path).exists())) {
                        val actual = try { storage.digest(path) } catch (_: java.io.FileNotFoundException) { null }
                        if (actual != null && actual != expected) throw IOException("Replaced source changed; retained")
                    }
                    delete(path)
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

    fun pendingPaths(): Set<String> = dao.jobs().flatMap { row ->
        runCatching {
            val job = gson.fromJson(row.payload, Journal::class.java)
            if (job.committed) job.retire else job.created.map { it.path }.filter(String::isNotEmpty)
        }.getOrDefault(emptyList())
    }.map(SafStorage::identity).toSet()

    fun apply(id: Long, at: Long, action: AudioEditAction, end: Long? = null,
        beforeCommit: () -> Unit = {}, splitNames: List<String>? = null, sourceStart: Long = 0, segments: String? = null, check: () -> Unit): List<Long> {
        check(); recover(); check()
        val record = requireNotNull(db.recordDao().getRecordById(id))
        require(!record.isMovedToRecycle && record.duration > 0)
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
                listOf(".txt", com.dimowner.audiorecorder.v2.transcription.TimedTranscript.EXTENSION)
                    .map { name.substringBeforeLast('.') + it }
            }
            destinations.firstOrNull { name -> existing.any { it.name.equals(name, ignoreCase = true) } }
                ?.let { throw AudioSplitNameConflict(it) }
        }
        val root = if (external) storage.rootDocument(requireNotNull(entry).rootUri) else parent
        val job = Journal(UUID.randomUUID().toString())
        val work = File(workRoot, job.id).apply { kotlin.check(mkdirs()) }
        save(job)
        try {
            val currentText = db.transcriptDao().get(id)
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
                val text = if (transcript?.state == Transcript.DONE) {
                    val timed = TranscriptFiles(context, db).readTimed(id)
                    val name = "original" + if (timed != null) com.dimowner.audiorecorder.v2.transcription.TimedTranscript.EXTENSION else ".txt"
                    val local = File(work, name).apply { writeText(timed?.encode() ?: TranscriptFiles(context, db).read(id), Charsets.UTF_8) }
                    reserve(job, folder, name, if (timed != null) "application/json" else "text/plain").also { copy(local.path, it, check) }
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
            val replacedHash = if (action == AudioEditAction.RESTORE) storage.digest(record.path, check) else sourceHash
            val outputHashes = mutableMapOf<String, String>()
            val ranges = editRanges(action, if (action == AudioEditAction.RESTORE) 0 else at,
                if (action == AudioEditAction.RESTORE) sourceRecord.duration else workingDuration,
                end ?: workingDuration, sourceStart)
            val pcmSource by lazy {
                val directory = File(work, "pcm").apply { kotlin.check(mkdir()) }
                AudioFileEditor().pcm(snapshot, directory, sourceRecord.duration, check)
            }
            val prepared = ranges.mapIndexed { index, range ->
                val directory = File(work, index.toString()).apply { kotlin.check(mkdir()) }
                val outputSegments = timeline?.slice(range.start, range.end)
                val rendered = if (timeline != null && (timeline.needsPcm || splitNames?.all { it.endsWith(".wav", ignoreCase = true) } == true && sourceRecord.format != "wav")) PcmEdits.render(pcmSource, File(directory, "clip.wav"), requireNotNull(outputSegments), check) else null
                val clipped = if (rendered != null) rendered.audio else if (action == AudioEditAction.RESTORE) EditedAudio(snapshot, sourceRecord.duration, sourceRecord.sampleRate, sourceRecord.channelCount, sourceRecord.bitrate)
                    else AudioFileEditor().cut(snapshot, directory,
                        outputSegments?.first()?.start ?: range.start, outputSegments?.last()?.end ?: range.end, check)
                val title = if (splitNames != null) splitNames[index].substringBeforeLast('.')
                    else if (action == AudioEditAction.SPLIT) "${record.name} — ${index + 1}" else if (action == AudioEditAction.RESTORE)
                    sourceRecord.name else record.name
                val extension = clipped.file.extension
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
                val oldAmps = sourceRecord.amps
                val amps = rendered?.amplitudes ?: if (oldAmps.isEmpty()) oldAmps else {
                    val first = ((outputSegments?.first()?.start ?: range.start) * oldAmps.size / sourceRecord.duration).toInt().coerceIn(0, oldAmps.size - 1)
                    val last = ((outputSegments?.last()?.end ?: range.end) * oldAmps.size / sourceRecord.duration).toInt().coerceIn(first + 1, oldAmps.size)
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
            val restoredText = if (action == AudioEditAction.RESTORE && original.text.isNotEmpty())
                storage.input(original.text).bufferedReader(Charsets.UTF_8).use { it.readText() } else null
            val restoredTimed = if (restoredText != null && (if (isDocumentPath(original.text)) storage.stat(original.text).name else File(original.text).name)
                    .endsWith(com.dimowner.audiorecorder.v2.transcription.TimedTranscript.EXTENSION))
                com.dimowner.audiorecorder.v2.transcription.TimedTranscript.decode(restoredText) else null
            save(job); check()
            val ids = mutableListOf<Long>()
            beforeCommit()
            db.runInTransaction {
                db.transcriptDao().delete(id)
                for (item in prepared) {
                    val newId = if (item.id == 0L) db.recordDao().insertRecord(item) else {
                        kotlin.check(db.recordDao().updateRecord(item) == 1); item.id
                    }
                    ids += newId
                    dao.save(original.copy(recordId = newId))
                    if (entry != null) db.libraryDao().save(entry.copy(recordId = newId, documentUri = item.path, sourcePath = "",
                        targetName = targetNames.getValue(item.path),
                        sha256 = outputHashes.getValue(item.path), modified = 0))
                    if (restoredText != null) {
                        db.transcriptDao().save(Transcript(newId, state = Transcript.DONE, text = restoredTimed?.text ?: restoredText, progress = 100,
                            alignmentJson = restoredTimed?.metadataJson().orEmpty(), sourceHash = restoredTimed?.sourceHash.orEmpty(),
                            engineId = restoredTimed?.engineId ?: Transcript.EXISTING_TEXT, audioDurationMs = sourceRecord.duration))
                        if (restoredTimed != null) db.transcriptDao().insertTokens(restoredTimed.tokens.rows(newId))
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
