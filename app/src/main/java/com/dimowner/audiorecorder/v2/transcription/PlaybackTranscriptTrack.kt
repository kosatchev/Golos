package com.dimowner.audiorecorder.v2.transcription

import android.os.SystemClock
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.audio.PlaybackInterval
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Kept off the screen altogether when there is no trustworthy timed transcript. */
@Composable
fun PlaybackTranscriptTrack(recordId: Long, path: String, vm: TranscriptionViewModel?,
    positionMs: Long, playing: Boolean, speed: Float, interval: PlaybackInterval?, onSeek: (Long) -> Unit) {
    if (recordId < 0 || vm == null) return
    val flow = remember(recordId, vm) { vm.repository.observeTranscript(recordId) }
    val transcript by flow.collectAsState(initial = null)
    val source = transcript
    val words by produceState<List<TranscriptWord>>(emptyList(), recordId, path, source?.alignmentJson,
        source?.state, source?.sidecarPath, source?.fileError) {
        value = emptyList()
        if (source?.state == Transcript.DONE) try {
            value = withContext(Dispatchers.IO) { vm.repository.readTimed(recordId)?.words().orEmpty() }
        } catch (cancel: CancellationException) { throw cancel
        } catch (failure: Exception) { timber.log.Timber.w(failure, "Timed transcript unavailable") }
    }
    if (words.isEmpty()) return
    TimedTextTrack(words, positionMs, playing, speed, interval, onSeek)
}

@Composable
internal fun TimedTextTrack(words: List<TranscriptWord>, positionMs: Long, playing: Boolean,
    speed: Float, interval: PlaybackInterval?, onSeek: (Long) -> Unit) {
    // Extrapolate between player callbacks so the active word follows audio on every frame.
    val position by produceState(positionMs, positionMs, playing, speed) {
        value = positionMs
        if (playing) {
            val started = SystemClock.uptimeMillis()
            while (true) { withFrameNanos { }
                value = (positionMs + ((SystemClock.uptimeMillis() - started) * speed).toLong())
                    .coerceAtMost(interval?.end ?: Long.MAX_VALUE)
            }
        }
    }
    val current = wordAt(words, position)
    // Keep context visible during silence; no word is falsely marked as spoken in a gap.
    val anchor = if (current >= 0) current else words.binarySearchBy(position) { it.startMs }
        .let { if (it >= 0) it else (-it - 2).coerceIn(0, words.lastIndex) }
    val list = rememberLazyListState()
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodyLarge
    val density = LocalDensity.current
    val description = stringResource(R.string.transcript_track)
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 48.dp).clipToBounds()
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        val padding = maxWidth / 2
        LaunchedEffect(anchor, words, style, playing) {
            val width = measurer.measure(words[anchor].text, style).size.width + with(density) { 12.dp.roundToPx() }
            val visible = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == anchor }
            if (playing && visible != null) {
                val viewportCenter = (list.layoutInfo.viewportStartOffset + list.layoutInfo.viewportEndOffset) / 2f
                list.animateScrollBy(visible.offset + visible.size / 2f - viewportCenter,
                    tween(180, easing = LinearOutSlowInEasing))
            } else if (playing) list.animateScrollToItem(anchor, width / 2)
            else list.scrollToItem(anchor, width / 2)
        }
        LazyRow(state = list, contentPadding = PaddingValues(horizontal = padding),
            userScrollEnabled = false, verticalAlignment = Alignment.CenterVertically) {
            itemsIndexed(words) { index, word ->
                val selected = interval?.takeIf { it.hasMarkers }?.let { wordOverlaps(word, it.start, it.end) } == true
                Text(word.text, style = style,
                    color = if (index == current) MaterialTheme.colorScheme.onSurface else
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.semantics { this.selected = selected }
                        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                            RoundedCornerShape(4.dp))
                        .clickable { onSeek(word.startMs) }.padding(horizontal = 6.dp, vertical = 8.dp))
            }
        }
    }
}
