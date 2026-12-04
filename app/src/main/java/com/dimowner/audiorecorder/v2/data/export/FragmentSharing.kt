package com.dimowner.audiorecorder.v2.data.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaFormat
import android.os.Parcelable
import androidx.core.content.FileProvider
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.audio.AudioExportService
import com.dimowner.audiorecorder.v2.editing.*
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import com.dimowner.audiorecorder.v2.transcription.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.parcelize.Parcelize
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Parcelize
data class FragmentShareRequest(val source: AudioEditSource, val start: Long, val end: Long,
    val segments: String? = null, val textOnly: Boolean = false, val token: String = UUID.randomUUID().toString()) : Parcelable

data class FragmentSource(val name: String, val audio: File?, val document: TimedTranscript?)
data class FragmentShareState(val token: String = "", val busy: Boolean = false,
    val intent: Intent? = null, val error: String = "", val delivering: Boolean = false)

/** The export service prepares files; a RESUMED route alone opens the Android chooser. */
@Singleton
class FragmentSharing @Inject constructor(@ApplicationContext private val context: Context,
    private val library: LibraryRepository) {
    private val mutable = MutableStateFlow(FragmentShareState())
    val state = mutable.asStateFlow()
    fun request(request: FragmentShareRequest) {
        val before = mutable.value
        if (before.busy || !mutable.compareAndSet(before, FragmentShareState(request.token, busy = true))) return
        try { AudioExportService.requestFragment(context, request) }
        catch (failure: Exception) { failed(request.token) }
    }
    fun take(token: String): FragmentShareState? {
        val before = mutable.value
        return before.takeIf { it.token == token && !it.busy && !it.delivering && mutable.compareAndSet(it,
            if (it.intent != null) FragmentShareState(token, delivering = true) else FragmentShareState()) }
    }
    fun cancelPending() { mutable.value = FragmentShareState() }
    fun failed(token: String) {
        mutable.update { if (it.token == token && it.busy) FragmentShareState(token,
            error = context.getString(R.string.fragment_share_failed)) else it }
    }
    fun delivered(token: String) {
        mutable.update { if (it.token == token && it.delivering) FragmentShareState() else it }
    }
    fun deliveryFailed(token: String) {
        mutable.update { if (it.token == token && it.delivering) FragmentShareState(token,
            error = context.getString(R.string.fragment_share_failed)) else it }
    }
    suspend fun prepare(request: FragmentShareRequest) {
        if (mutable.value.let { it.token != request.token || !it.busy }) return
        val coroutine = currentCoroutineContext()
        val check = {
            coroutine.ensureActive()
            if (mutable.value.let { it.token != request.token || !it.busy }) throw CancellationException("Share cancelled")
        }
        val root = File(context.cacheDir, "fragment-share")
        val working = File(root, "work-${request.token}")
        val ready = File(root, "ready-${request.token}")
        try {
            require(request.start >= 0 && request.start < request.end)
            root.mkdirs()
            // Only this feature's old delivered files are retired; active work is untouched.
            root.listFiles()?.filter { it.name.startsWith("ready-") &&
                System.currentTimeMillis() - it.lastModified() > 24 * 60 * 60 * 1000L }?.forEach { it.deleteRecursively() }
            working.mkdirs()
            val input = library.prepareFragment(request.source, File(working, "input"), !request.textOnly, check)
            val segments = request.segments?.let { AudioSegments.decode(it, request.source.duration) }
                ?: listOf(AudioSegment(0, request.source.duration))
            require(request.end <= segments.timelineDuration)
            val selected = segments.slice(request.start, request.end)
            val intent = if (request.textOnly) {
                val document = requireNotNull(input.document) { "No timed transcript" }
                val content = SearchableTranscript(document.text, document.words()).onTimeline(segments, check)
                val text = content.timedWords.filter { wordOverlaps(it, request.start, request.end) }
                    .joinToString(" ") { it.text }
                require(text.isNotBlank()) { "Selection contains no transcript words" }
                if (text.length <= 64 * 1024) Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                else {
                    kotlin.check(ready.mkdirs())
                    val file = File(ready, "fragment.txt").apply { writeText(text, Charsets.UTF_8) }
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.app_file_provider", file)
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(file.name, uri) }
                }
            } else {
                kotlin.check(ready.mkdirs())
                val filename = input.name.substringBeforeLast('.').map { if (it in "/\\:*?" || it.code == 34 || it in "<>|") '_' else it }.joinToString("").take(100)
                val output = File(ready, "$filename-${request.start}-${request.end}.m4a")
                val audio = requireNotNull(input.audio)
                val sourceProfile = AudioEncoding.inspect(context, audio.path, "m4a")
                val copyFrames = selected.size == 1 && selected.canCopyPackets && !selected.hasPacketMute &&
                    sourceProfile?.mime == MediaFormat.MIMETYPE_AUDIO_AAC && sourceProfile.packetSilence
                if (copyFrames) {
                    val cut = AudioFileEditor().cut(audio, working, selected.single().start, selected.single().end, check)
                    kotlin.check(cut.file.renameTo(output))
                } else {
                    val pcm = AudioFileEditor().pcm(audio, working, request.source.duration, check)
                    val wave = File(working, "selected.wav")
                    val rendered = PcmEdits.render(pcm, wave, selected, check)
                    val profile = AudioExportProfile(MediaFormat.MIMETYPE_AUDIO_AAC, rendered.audio.rate,
                        rendered.audio.channels, if (rendered.audio.channels == 1) 96_000 else 160_000, "m4a", false)
                    AudioEncoding.encode(wave, output, profile, check)
                }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.app_file_provider", output)
                Intent(Intent.ACTION_SEND).setType("audio/mp4").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(output.name, uri) }
            }
            check()
            val before = mutable.value
            if (before.token != request.token || !before.busy ||
                !mutable.compareAndSet(before, FragmentShareState(request.token, intent = intent))) ready.deleteRecursively()
        } catch (cancel: CancellationException) {
            ready.deleteRecursively()
            mutable.update { if (it.token == request.token && it.busy) FragmentShareState() else it }
            if (!coroutine.isActive) throw cancel
        } catch (failure: Exception) {
            timber.log.Timber.w(failure, "Fragment share failed")
            ready.deleteRecursively(); failed(request.token)
        } finally { working.deleteRecursively() }
    }
}
