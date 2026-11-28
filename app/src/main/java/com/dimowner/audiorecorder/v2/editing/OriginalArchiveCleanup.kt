package com.dimowner.audiorecorder.v2.editing

import android.provider.DocumentsContract
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.library.LibraryDocument
import com.dimowner.audiorecorder.v2.library.SafStorage
import com.dimowner.audiorecorder.v2.library.isDocumentPath
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest

internal data class OriginalCleanupPlan(val directory: String, val hashes: Map<String, String>)

/** Resolves ownership and hashes; the journal persists the complete plan before performing deletes. */
internal class OriginalArchiveCleanup(private val db: AppDatabase, private val storage: SafStorage,
    private val children: (String) -> List<LibraryDocument>) {
    fun plan(origin: EditOrigin): OriginalCleanupPlan? {
        if (db.editDao().origins().any { SafStorage.identity(it.audio) == SafStorage.identity(origin.audio) }) return null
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
        val metadata = children(directory).firstOrNull { it.name == "metadata.json" }
        val paths = listOf(origin.audio, origin.text).filter(String::isNotEmpty) + listOfNotNull(metadata?.uri)
        val hashes = linkedMapOf<String, String>()
        for (path in paths) {
            val hash = try { storage.digest(path) } catch (_: FileNotFoundException) { continue }
            if (path == metadata?.uri) require(hash == MessageDigest.getInstance("SHA-256")
                .digest(origin.metadata.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) })
            hashes[path] = hash
        }
        return OriginalCleanupPlan(directory, hashes)
    }
}
