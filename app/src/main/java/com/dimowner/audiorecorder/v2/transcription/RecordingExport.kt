package com.dimowner.audiorecorder.v2.transcription

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.audio.AudioDecoder
import com.dimowner.audiorecorder.util.OnCopyListener
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CancellationException

/** Both destinations are reserved before copying; a failed pair is removed together. */
internal interface ExportTarget {
    fun output(): OutputStream
    fun publish()
    fun delete()
}

internal fun copyRecordingPair(audio: File, text: File, targets: List<ExportTarget>, listener: OnCopyListener?) {
    require(targets.size == 2)
    copyRecordingFiles(listOf(audio, text), targets, listener)
}

/** Close every stream before publishing or removing an owned destination. */
internal fun copyRecordingFiles(sources: List<File>, targets: List<ExportTarget>, listener: OnCopyListener?) {
    require(sources.isNotEmpty() && sources.size == targets.size)
    var copied = 0L
    val total = sources.sumOf { it.length() }.coerceAtLeast(1)
    try {
        sources.zip(targets).forEach { (source, target) ->
            source.inputStream().buffered().use { input -> target.output().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (listener?.isCancel == true) throw CancellationException()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    copied += count
                    listener?.onCopyProgress((copied * 100 / total).toInt())
                }
                output.flush()
            } }
        }
        if (listener?.isCancel == true) throw CancellationException()
        targets.forEach { it.publish() }
    } catch (failure: Exception) {
        targets.forEach { try { it.delete() } catch (cleanup: Exception) { failure.addSuppressed(cleanup) } }
        throw failure
    }
}

internal fun downloadRecordingPair(context: Context, audio: File, text: File, listener: OnCopyListener?) {
    try {
        val targets = if (Build.VERSION.SDK_INT >= 29) reserveMediaPair(context, audio) else reserveFilePair(audio)
        copyRecordingPair(audio, text, targets, listener)
        listener?.onCopyFinish(context.getString(R.string.downloading_success, audio.name))
    } catch (_: CancellationException) { listener?.onCanceled()
    } catch (failure: Exception) {
        timber.log.Timber.w(failure, "Audio and transcript export failed")
        listener?.onError(context.getString(R.string.downloading_failed, audio.name))
    }
}

@androidx.annotation.RequiresApi(29)
private fun reserveMediaPair(context: Context, audio: File): List<ExportTarget> {
    val resolver = context.contentResolver
    fun name(uri: Uri): String = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)!!.use {
        check(it.moveToFirst()); it.getString(0)
    }
    fun reserve(displayName: String, mime: String): Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }) ?: throw IOException("Cannot reserve export file")
    val mime = AudioDecoder.readRecordMime(audio) ?: "application/octet-stream"
    for (attempt in 0..32) {
        val created = mutableListOf<Uri>()
        try {
            val stem = audio.nameWithoutExtension + if (attempt == 0) "" else " ($attempt)"
            val audioUri = reserve("$stem.${audio.extension}", mime).also { created += it }
            val actualStem = name(audioUri).substringBeforeLast('.')
            val textName = "$actualStem.txt"
            val textUri = reserve(textName, "text/plain").also { created += it }
            if (name(textUri) != textName) {
                created.forEach { resolver.delete(it, null, null) }
                continue
            }
            return created.map { uri -> object : ExportTarget {
                override fun output() = resolver.openOutputStream(uri, "wt") ?: throw IOException("Export write refused")
                override fun publish() { check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1) }
                override fun delete() { resolver.delete(uri, null, null) }
            } }
        } catch (failure: Exception) {
            created.forEach { try { resolver.delete(it, null, null) } catch (_: Exception) {} }
            if (failure !is android.database.sqlite.SQLiteConstraintException) throw failure
        }
    }
    throw IOException("Cannot allocate matching export names")
}

@Suppress("DEPRECATION")
private fun reserveFilePair(audio: File): List<ExportTarget> {
    val directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    check(directory.isDirectory || directory.mkdirs())
    for (attempt in 0..32) {
        val stem = audio.nameWithoutExtension + if (attempt == 0) "" else " ($attempt)"
        val targets = listOf(File(directory, "$stem.${audio.extension}"), File(directory, "$stem.txt"))
        if (targets.any { it.exists() }) continue
        val reserved = mutableListOf<File>()
        try {
            targets.forEach { check(it.createNewFile()); reserved += it }
            return targets.map { file -> object : ExportTarget {
                override fun output() = file.outputStream()
                override fun publish() { java.io.FileOutputStream(file, true).use { it.fd.sync() } }
                override fun delete() { check(!file.exists() || file.delete()) }
            } }
        } catch (failure: Exception) { reserved.forEach { it.delete() }; throw failure }
    }
    throw IOException("Cannot allocate matching export names")
}
