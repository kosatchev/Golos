package com.dimowner.audiorecorder.v2.library

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.dimowner.audiorecorder.v2.audio.AacFrameIndex
import java.io.File
import java.io.IOException

/** A document is an opaque provider identity, never an assumed filesystem path. */
sealed interface AudioLocation {
    val value: String
    data class LocalFile(val file: File) : AudioLocation { override val value get() = file.path }
    data class Document(override val value: String) : AudioLocation {
        init { require(value.startsWith("content://") && !value.toUri().authority.isNullOrEmpty()) }
        val uri: Uri get() = value.toUri()
    }
    companion object {
        fun parse(value: String): AudioLocation {
            require(value.isNotBlank())
            return when {
                value.startsWith("content://") -> Document(value)
                value.startsWith("file://") -> LocalFile(File(requireNotNull(value.toUri().path)))
                else -> { require("://" !in value); LocalFile(File(value)) }
            }
        }
    }
}

/** Local operations and provider operations have explicit capabilities and failure behaviour. */
internal class AudioStorage(private val context: Context, private val documents: SafStorage) {
    fun exists(location: AudioLocation): Boolean = when (location) {
        is AudioLocation.LocalFile -> location.file.exists()
        is AudioLocation.Document -> context.contentResolver.query(location.uri,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
            ?.use { it.moveToFirst() } ?: throw IOException("Document provider unavailable")
    }
    fun delete(location: AudioLocation): Boolean = when (location) {
        is AudioLocation.Document -> documents.delete(location.value)
        is AudioLocation.LocalFile -> { AacFrameIndex.delete(location.file); location.file.delete() }
    }
}
