package com.dimowner.audiorecorder.v2.library

import java.io.IOException

/** Operations are deliberately small so interruption at every boundary is recoverable. */
interface TransferPort {
    fun save(entry: LibraryEntry)
    fun digest(path: String): String
    fun obtainTarget(entry: LibraryEntry): String
    fun copy(source: String, target: String)
    /** Atomically changes the record location and marks the journal READY. */
    fun commit(entry: LibraryEntry)
    fun sourceExists(path: String): Boolean
    fun deleteSource(path: String): Boolean
}

class VerifiedTransfer(private val port: TransferPort) {
    fun run(initial: LibraryEntry): LibraryEntry {
        var entry = initial
        if (entry.state != LibraryEntry.READY) {
            val hash = port.digest(entry.sourcePath)
            entry = entry.copy(sha256 = hash, state = LibraryEntry.COPYING, error = "")
            port.save(entry)
            val target = port.obtainTarget(entry)
            entry = entry.copy(documentUri = target)
            // Persist the URI BEFORE writing. A retry reuses the same partial document.
            port.save(entry)
            val alreadyComplete = try { port.digest(target) == hash } catch (_: IOException) { false }
            if (!alreadyComplete) port.copy(entry.sourcePath, target)
            if (port.digest(target) != hash || port.digest(entry.sourcePath) != hash) {
                throw IOException("Copy verification failed")
            }
            entry = entry.copy(state = LibraryEntry.READY, available = true)
            port.commit(entry)
        }
        // A process may have stopped AFTER commit, but BEFORE removing the source.
        if (entry.sourcePath.isNotEmpty()) {
            if (port.sourceExists(entry.sourcePath)) {
                if (port.digest(entry.documentUri) != entry.sha256 || port.digest(entry.sourcePath) != entry.sha256) {
                    throw IOException("Source or destination changed; source retained")
                }
                if (!port.deleteSource(entry.sourcePath)) throw IOException("Cannot remove verified source")
            }
            entry = entry.copy(sourcePath = "", error = "")
            port.save(entry)
        }
        return entry
    }
}
