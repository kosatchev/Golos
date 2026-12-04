package com.dimowner.audiorecorder.v2.app.editor

import androidx.core.net.toUri
import android.content.Context
import com.dimowner.audiorecorder.v2.editing.*
import com.dimowner.audiorecorder.v2.library.LibraryPaths
import java.io.File
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** PCM is prepared at most once per session; undo history contains only segment metadata. */
internal class EditorPreviewCache(private val context: Context) {
    private val directory = File(context.cacheDir, "editor-preview/${android.os.Process.myPid()}-${UUID.randomUUID()}")
    private val mutex = Mutex()
    private var pcm: File? = null
    private var renderedSegments: List<AudioSegment>? = null
    private var rendered: PcmEdits.Result? = null

    private fun prepare(path: String, duration: Long, check: () -> Unit): File {
        pcm?.let { return it }
        // Remove only previous-process caches; other open editors in this process keep theirs.
        directory.parentFile?.listFiles()?.filter { !it.name.startsWith("${android.os.Process.myPid()}-") }
            ?.forEach { it.deleteRecursively() }
        kotlin.check(directory.exists() || directory.mkdirs())
        val source = File(directory, "source.audio")
        val resolved = LibraryPaths.resolve(context, path)
        val input = if (resolved.startsWith("content://") || resolved.startsWith("file://"))
            requireNotNull(context.contentResolver.openInputStream(resolved.toUri())) else File(resolved).inputStream()
        input.use { from -> source.outputStream().use { to ->
            val buffer = ByteArray(256 * 1024)
            while (true) { check(); val n = from.read(buffer); if (n < 0) break; to.write(buffer, 0, n) }
        } }
        return AudioFileEditor().pcm(source, directory, duration, check).also { pcm = it }
    }
    suspend fun render(path: String, duration: Long, segments: List<AudioSegment>, check: () -> Unit): PcmEdits.Result = mutex.withLock {
        if (renderedSegments == segments && rendered?.audio?.file?.exists() == true) return@withLock requireNotNull(rendered)
        val source = prepare(path, duration, check)
        val target = File(directory, "preview.wav")
        rendered = null; renderedSegments = null
        PcmEdits.render(source, target, segments, check).also { rendered = it; renderedSegments = segments.toList() }
    }
    suspend fun clipping(path: String, duration: Long, segments: List<AudioSegment>, check: () -> Unit): Boolean = mutex.withLock {
        PcmEdits.render(prepare(path, duration, check), null, segments, check).clippedSamples > 0
    }
    suspend fun peak(path: String, duration: Long, segments: List<AudioSegment>, check: () -> Unit): Double = mutex.withLock {
        PcmEdits.render(prepare(path, duration, check), null, segments, check).peakAbsolute
    }
    suspend fun pauses(path: String, duration: Long, segments: List<AudioSegment>, check: () -> Unit): List<PauseRange> = mutex.withLock {
        val source = prepare(path, duration, check)
        val target = File(directory, "pause-analysis.wav")
        try {
            PcmEdits.render(source, target, segments, check)
            PauseRemoval.detect(target, check)
        } finally { target.delete() }
    }
    suspend fun clear() = mutex.withLock { directory.deleteRecursively(); pcm = null; rendered = null; renderedSegments = null }
}
