package com.dimowner.audiorecorder.v2.library

import androidx.core.net.toUri
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

data class LibraryDocument(
    val uri: String, val name: String, val mime: String, val size: Long, val modified: Long,
) {
    val isDirectory get() = mime == DocumentsContract.Document.MIME_TYPE_DIR
}

/** Never translates a document URI into an assumed filesystem path. */
class SafStorage(private val context: Context) {
    private val resolver get() = context.contentResolver

    fun rootDocument(tree: String): String = DocumentsContract.buildDocumentUriUsingTree(
        tree.toUri(), DocumentsContract.getTreeDocumentId(tree.toUri()),
    ).toString()

    fun children(folder: String): List<LibraryDocument> {
        val uri = folder.toUri()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getDocumentId(uri))
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val result = mutableListOf<LibraryDocument>()
        val cursor = resolver.query(children, projection, android.os.Bundle.EMPTY, null) ?: throw IOException("Folder unavailable")
        cursor.use {
            while (it.moveToNext()) {
                result += LibraryDocument(
                    DocumentsContract.buildDocumentUriUsingTree(uri, it.getString(0)).toString(),
                    it.getString(1) ?: "", it.getString(2) ?: "", it.getLong(3), it.getLong(4),
                )
            }
        }
        return result
    }

    fun create(folder: String, mime: String, name: String): String =
        DocumentsContract.createDocument(resolver, folder.toUri(), mime, name)?.toString()
            ?: throw IOException("Cannot create document")

    fun rename(uri: String, name: String): String =
        DocumentsContract.renameDocument(resolver, uri.toUri(), name)?.toString()
            ?: throw IOException("Cannot rename document")

    fun delete(uri: String): Boolean = DocumentsContract.deleteDocument(resolver, uri.toUri())

    fun stat(path: String): LibraryDocument {
        val cursor = resolver.query(path.toUri(), arrayOf(
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        ), android.os.Bundle.EMPTY, null) ?: throw IOException("Document provider unavailable")
        return cursor.use {
            if (!it.moveToFirst()) throw java.io.FileNotFoundException(path)
            LibraryDocument(path, it.getString(0) ?: "", it.getString(1) ?: "", it.getLong(2), it.getLong(3))
        }
    }

    fun input(path: String): InputStream = open(AudioLocation.parse(path))

    fun open(location: AudioLocation): InputStream = when (location) {
        is AudioLocation.Document -> resolver.openInputStream(location.uri) ?: throw IOException("File unavailable")
        is AudioLocation.LocalFile -> location.file.inputStream()
    }

    fun copy(source: String, destination: String, checkCancelled: () -> Unit = {}) {
        input(source).use { input ->
            (resolver.openOutputStream(destination.toUri(), "wt") ?: throw IOException("Cannot write file")).use {
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancelled()
                    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                    val count = input.read(buffer)
                    if (count < 0) break
                    it.write(buffer, 0, count)
                }
                it.flush()
            }
        }
    }

    fun digest(path: String, checkCancelled: () -> Unit = {}): String = input(path).use { sha256(it, checkCancelled) }

    fun metadata(doc: LibraryDocument): AudioMetadata {
        val extractor = MediaExtractor()
        try {
            if (isDocumentPath(doc.uri)) extractor.setDataSource(context, doc.uri.toUri(), null)
            else extractor.setDataSource(doc.uri)
            val track = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw IOException("No supported audio track")
            fun number(key: String) = if (track.containsKey(key)) track.getInteger(key) else 0
            var duration = if (track.containsKey(MediaFormat.KEY_DURATION)) track.getLong(MediaFormat.KEY_DURATION) / 1000 else 0
            if (duration <= 0) {
                val retriever = MediaMetadataRetriever()
                try {
                    if (isDocumentPath(doc.uri)) retriever.setDataSource(context, doc.uri.toUri())
                    else retriever.setDataSource(doc.uri)
                    duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                } finally { retriever.release() }
            }
            require(duration > 0) { "Audio is empty or incomplete" }
            return AudioMetadata(duration, number(MediaFormat.KEY_SAMPLE_RATE), number(MediaFormat.KEY_CHANNEL_COUNT), number(MediaFormat.KEY_BIT_RATE))
        } finally { extractor.release() }
    }

    companion object {
        fun identity(path: String): String {
            if (!isDocumentPath(path)) return path
            val uri = path.toUri()
            return try { "${uri.authority}:${DocumentsContract.getDocumentId(uri)}" } catch (_: IllegalArgumentException) { path }
        }
        val extensions = setOf("m4a", "wav", "3gp", "3gpp", "amr", "mp3", "ogg", "flac", "aac", "opus", "mp4")
        fun supported(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT) in extensions
        fun validName(name: String) = name.isNotBlank() && name !in setOf(".", "..") &&
            name.none { it == '/' || it == '\\' || it.code < 32 } && name.length <= 180 &&
            // Leave room for the audio extension and both current/legacy document suffixes.
            name.toByteArray(Charsets.UTF_8).size <= 240
        fun sha256(input: InputStream, checkCancelled: () -> Unit = {}): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkCancelled()
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

data class AudioMetadata(val duration: Long, val sampleRate: Int, val channels: Int, val bitrate: Int)

/** Access failures are not proof that a removable/cloud document was deleted. */
fun isDocumentPath(path: String) = path.startsWith("content://")
