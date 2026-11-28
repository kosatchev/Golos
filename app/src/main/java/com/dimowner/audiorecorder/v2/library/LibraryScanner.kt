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

/** Enumeration and reconciliation run under the repository's mutation lock. */
internal class LibraryScanner(private val database: AppDatabase, private val storage: SafStorage,
    private val transcriptFiles: TranscriptFiles, private val pendingPaths: () -> Set<String>,
    private val processing: Set<Long>) {
    private val dao get() = database.libraryDao()
    private val records get() = database.recordDao()
    suspend fun scan(root: String, seenDocuments: MutableSet<String>): List<LibraryFolder> {
        val coroutine = currentCoroutineContext()
        val rootDocument = storage.rootDocument(root)
        val discovered = mutableListOf<Pair<LibraryFolder, LibraryDocument>>()
        val folderDocuments = mutableMapOf<String, List<LibraryDocument>>()
        val pendingEdits = pendingPaths()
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

}
