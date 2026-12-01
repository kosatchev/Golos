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

/** Uses the existing durable transfer journal; caller supplies the shared mutation lock. */
internal class LibraryTransfers(private val database: AppDatabase, private val storage: SafStorage,
    private val files: AudioStorage, private val transcriptFiles: TranscriptFiles,
    private val publish: () -> Unit, private val errorMessage: (Exception) -> String) {
    private val dao get() = database.libraryDao()
    private val records get() = database.recordDao()
    suspend fun transfer(initial: LibraryEntry) {
        val coroutine = currentCoroutineContext()
        try {
            // The empty folder URI is a durable intent: retry creation when the tree grant returns.
            val prepared = if (initial.folderUri.isEmpty() && initial.folderPath == LibraryRepository.IMPORT_DIRECTORY) {
                val root = storage.rootDocument(initial.rootUri)
                val folder = storage.children(root).firstOrNull { it.isDirectory && it.name == LibraryRepository.IMPORT_DIRECTORY }?.uri
                    ?: storage.create(root, DocumentsContract.Document.MIME_TYPE_DIR, LibraryRepository.IMPORT_DIRECTORY)
                initial.copy(folderUri = folder).also { dao.save(it) }
            } else initial
            // Old imports used an ordinary basename as a reservation. It proves no ownership.
            val reserved = if (prepared.state != LibraryEntry.READY && !TransferNames.reserved(prepared.targetName))
                prepared.copy(targetName = TransferNames.create(prepared.targetName), documentUri = "",
                    state = LibraryEntry.WAITING, sha256 = "").also { dao.save(it) }
                else prepared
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
                override fun sourceExists(path: String) = files.exists(AudioLocation.parse(path))
                override fun deleteSource(path: String): Boolean {
                    coroutine.ensureActive()
                    transcriptFiles.ensure(initial.recordId)
                    return files.delete(AudioLocation.parse(path))
                }
            }).run(reserved)
        } catch (cancel: CancellationException) { throw cancel
        } catch (error: Exception) {
            Timber.w(error, "Transfer failed for record %d; source retained", initial.recordId)
            dao.get(initial.recordId)?.let { dao.save(it.copy(error = errorMessage(error))) }
        }
        publish()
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
