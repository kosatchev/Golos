package com.dimowner.audiorecorder.v2.library

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.dimowner.audiorecorder.v2.audio.NotEnoughSpaceException
import com.dimowner.audiorecorder.v2.data.FileDataSource
import com.dimowner.audiorecorder.v2.data.model.safeRecordingName
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class ImportMetadataReader @Inject constructor(@ApplicationContext private val context: Context) {
    fun read(file: File): AudioMetadata = SafStorage(context).metadata(
        LibraryDocument(file.path, file.name, "", file.length(), file.lastModified()))
}

/** Both entry points use this cancellable copy/registration path and the same library lock. */
class AudioImporter @Inject constructor(@ApplicationContext private val context: Context,
    private val library: LibraryRepository, private val files: FileDataSource, private val metadata: ImportMetadataReader) {
    suspend fun import(uri: Uri, destination: LibrarySnapshot, openAfter: Boolean): Long {
        require(uri.scheme == "content")
        val resolver = context.contentResolver
        val (displayName, size) = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (!it.moveToFirst()) throw IOException("Missing audio name")
            val sizeColumn = it.getColumnIndex(OpenableColumns.SIZE)
            it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) to
                if (sizeColumn >= 0 && !it.isNull(sizeColumn)) it.getLong(sizeColumn) else 0L
        } ?: throw IOException("Missing audio metadata")
        require(SafStorage.supported(displayName)) { "Unsupported audio format" }
        val available = runCatching { if (openAfter) files.getAvailableSpace() else context.getSystemService(android.os.storage.StorageManager::class.java).let { storage ->
            storage.getAllocatableBytes(storage.getUuidForPath(context.filesDir))
        } }.getOrDefault(0L)
        if (size > 0 && available in 1 until size) throw NotEnoughSpaceException()
        val name = File(displayName.replace('\\', '/')).name
        val extension = name.substringAfterLast('.').lowercase(Locale.ROOT)
        val stem = name.substringBeforeLast('.')
        val file = if (openAfter) files.createRecordFile("${safeRecordingName(stem)}.$extension") else {
            val directory = File(context.filesDir, LibraryRepository.IMPORT_DIRECTORY)
            check(directory.isDirectory || directory.mkdirs())
            File(directory, "${safeRecordingName(stem, " (${UUID.randomUUID()})")}.$extension")
        }
        var registered = false
        try {
            (resolver.openInputStream(uri) ?: throw IOException("Audio read refused")).use { input -> file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            } }
            return library.importAudio(file, metadata.read(file), destination) { registered = true }
        } finally { if (!registered) file.delete() }
    }
}

data class ImportProgress(val pending: Int = 0, val openedRecordId: Long = -1, val openRevision: Long = 0)

@Singleton
class AudioImportStatus @Inject constructor() {
    private val mutable = MutableStateFlow(ImportProgress())
    val state = mutable.asStateFlow()
    fun begin() { mutable.update { it.copy(pending = it.pending + 1) } }
    fun opened(id: Long) { mutable.update { it.copy(openedRecordId = id, openRevision = it.openRevision + 1) } }
    fun finish() { mutable.update { it.copy(pending = (it.pending - 1).coerceAtLeast(0)) } }
}
