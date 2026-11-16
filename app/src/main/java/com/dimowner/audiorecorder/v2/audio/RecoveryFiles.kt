package com.dimowner.audiorecorder.v2.audio

import java.io.Closeable
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Only files created by this attempt may be truncated or removed during recovery. */
internal class RecoveryFiles(private val original: File) : Closeable {
    private val owned = mutableListOf<File>()

    fun create(extension: String): File = File.createTempFile(
        ".golos-recovery-", ".$extension", requireNotNull(original.absoluteFile.parentFile),
    ).also(owned::add)

    override fun close() { owned.forEach { it.delete() } }

    companion object {
        /** Both files are on the same filesystem. Never delete the source before publication. */
        fun replace(prepared: File, original: File) {
            if (!prepared.isFile || prepared.length() == 0L) throw java.io.IOException("Recovered audio is unavailable")
            java.io.RandomAccessFile(prepared, "rw").use { it.fd.sync() }
            try {
                Files.move(prepared.toPath(), original.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(prepared.toPath(), original.toPath(), REPLACE_EXISTING)
            }
        }
    }
}
