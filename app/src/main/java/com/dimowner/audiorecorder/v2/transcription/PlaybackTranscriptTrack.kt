package com.dimowner.audiorecorder.v2.transcription

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.background
import com.dimowner.audiorecorder.v2.app.components.BookmarkTextDividers
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.text.style.TextDecoration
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.audio.PlaybackInterval
import com.dimowner.audiorecorder.v2.editing.AudioSegment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import kotlin.math.roundToLong

/** Timed transcripts get a moving track; older text-only transcripts get a search reader. */
@Composable
fun PlaybackTranscriptTrack(recordId: Long, path: String, vm: TranscriptionPresentation?,
    positionMs: Long, playing: Boolean, speed: Float, interval: PlaybackInterval?, onSeek: (Long) -> Unit,
    onSeekStart: () -> Unit = {}, onSeekProgress: (Long) -> Unit = onSeek,
    onSeekEnd: (Long) -> Unit = onSeek, onPause: () -> Unit = {},
    onSelectRange: (Long, Long) -> Unit = { _, _ -> },
    timelineSegments: List<AudioSegment>? = null, enabled: Boolean = true, selectionResetKey: Int = 0, interactionState: TranscriptInteractionState? = null, bookmarks: List<AudioBookmark> = emptyList()) {
    val interaction = interactionState ?: rememberTranscriptInteractionState(recordId)
    if (recordId < 0 || vm == null) return
    val flow = remember(recordId, vm) { vm.observeTranscript(recordId) }
    val transcript by flow.collectAsStateWithLifecycle(initialValue = null)
    val source = transcript
    val content by key(recordId, path, source?.sourceHash) { produceState<SearchableTranscript?>(null, recordId, path, source?.alignmentJson, source?.alignmentRevision,
        source?.state, source?.sidecarPath, source?.fileError, source?.text) {
        value = null
        if (source?.state == Transcript.DONE) try {
            value = withContext(Dispatchers.IO) {
                val timed = try { vm.readTimed(recordId) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (failure: Exception) { timber.log.Timber.w(failure, "Timed transcript unavailable"); null }
                SearchableTranscript(timed?.text ?: vm.read(recordId), timed?.words().orEmpty())
            }
        } catch (cancel: CancellationException) { throw cancel
        } catch (failure: Exception) { timber.log.Timber.w(failure, "Transcript unavailable") }
    }
    }
    val original = content ?: return
    val data = if (timelineSegments == null) original else {
        val mapped by produceState<EditorTranscript?>(null, original, timelineSegments) {
            value = null
            value = withContext(Dispatchers.Default) {
                val context = coroutineContext
                EditorTranscript(original, timelineSegments, original.onTimeline(timelineSegments) { context.ensureActive() })
            }
        }
        mapped?.takeIf { it.source === original && it.segments == timelineSegments }?.content ?: return
    }
    if (data.labels.isEmpty()) return
    key(recordId, path) {
        TranscriptSearchPlayer(data, positionMs, playing, speed, interval, onSeek,
            onSeekStart, onSeekProgress, onSeekEnd, onPause, onSelectRange, enabled, selectionResetKey, interaction, bookmarks)
    }
}

private data class EditorTranscript(val source: SearchableTranscript, val segments: List<AudioSegment>, val content: SearchableTranscript)

private data class TextDrag(val time: Double, val offset: Double, val timelineOffset: Double, val min: Double, val max: Double)

@Composable
internal fun TimedTextTrack(words: List<TranscriptWord>, positionMs: Long, playing: Boolean,
    speed: Float, interval: PlaybackInterval?, onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onSeekStart: () -> Unit = {}, onSeekProgress: (Long) -> Unit = onSeek,
    onSeekEnd: (Long) -> Unit = onSeek,
    matchedWords: BooleanArray? = null, onWordTap: ((Int, Long) -> Unit)? = null,
    onWordLongPress: ((Int) -> Unit)? = null, wordMenu: @Composable (Int) -> Unit = {}, enabled: Boolean = true, bookmarks: List<AudioBookmark> = emptyList()) {
    val dividers = remember(words, bookmarks) { bookmarkDividers(words, bookmarks) }
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val style = MaterialTheme.typography.bodyLarge
    val density = LocalDensity.current
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    // Match each side's actual layout rounding, including fractional screen densities.
    val wordPadding = with(density) { 2.0 * 6.dp.roundToPx() }
    val duration = interval?.duration ?: remember(words) { words.maxOf { it.endMs }.coerceAtLeast(1) }
    val track = remember(words, duration) { transcriptTrackItems(words, duration) }
    val trackWords = remember(track) { track.map { it.word } }
    val trackLookup = remember(trackWords) { TranscriptWordLookup(trackWords) }
    val wordLookup = remember(words) { TranscriptWordLookup(words) }
    val motion by produceState<TranscriptMotion?>(null, track, measurer, style, wordPadding, duration, density) {
        value = null
        val widths = DoubleArray(track.size)
        for (i in track.indices) {
            widths[i] = if (track[i].isPause) with(density) { track[i].pauseWidthDp.toFloat().dp.roundToPx().toDouble() }
                else measurer.measure(track[i].word.text, style).size.width.coerceAtLeast(1) + wordPadding
            // Preparing a long recording must leave time for input and rendering.
            if (i % 32 == 31) yield()
        }
        value = TranscriptMotion(trackWords, widths, duration, wordPadding)
    }
    val scale = motion ?: return
    val clock = remember(scale) { TranscriptPlaybackClock() }
    val initialOffset = remember(scale) {
        trackLookup.at(positionMs).takeIf { it >= 0 }?.let(scale::wordCenter)
            ?: scale.offsetAt(positionMs.toDouble())
    }
    val viewport = remember(scale) { TranscriptReadingViewport(initialOffset, scale.totalWidth) }
    val transition = remember(scale) { Animatable(1f) }
    var viewportFrom by remember(scale) { mutableDoubleStateOf(initialOffset) }
    var viewportTo by remember(scale) { mutableDoubleStateOf(initialOffset) }
    var viewportReset by remember(scale) { mutableStateOf<Double?>(null) }
    var viewportRevision by remember(scale) { mutableIntStateOf(0) }
    var viewportWidth by remember(scale) { mutableIntStateOf(0) }
    var framePosition by remember(scale) { mutableDoubleStateOf(positionMs.toDouble()) }
    var drag by remember(scale) { mutableStateOf<TextDrag?>(null) }
    var pendingDragTime by remember(scale) { mutableStateOf<Long?>(null) }
    var lastReport by remember(scale) { mutableStateOf<Long?>(null) }
    LaunchedEffect(positionMs, playing, speed, interval?.end, interval?.repeat, scale) {
        val now = SystemClock.uptimeMillis()
        val previousTime = framePosition
        val continuous = clock.update(positionMs, playing, speed, now, interval?.takeIf { it.repeat }?.end)
        val before = lastReport
        val manual = drag != null || pendingDragTime == positionMs
        if (!manual && before != null && positionMs != before &&
            (!playing || positionMs < before || !continuous && abs(previousTime - positionMs) > 250)) {
            viewportReset = scale.offsetAt(positionMs.toDouble())
            viewportRevision++
        }
        if (drag == null && pendingDragTime != positionMs) pendingDragTime = null
        lastReport = positionMs
        framePosition = clock.positionAt(now)
        if (playing) while (true) {
            withFrameNanos { }
            framePosition = clock.positionAt(SystemClock.uptimeMillis())
                .coerceIn(0.0, (interval?.end ?: duration).toDouble())
        }
    }
    LaunchedEffect(scale, playing, drag != null, viewportRevision) {
        if (drag != null) return@LaunchedEffect
        viewportReset?.let { offset ->
            viewportFrom = offset; viewportTo = offset
            transition.snapTo(1f)
            viewport.reset(offset)
            viewportReset = null
        }
        if (!playing) return@LaunchedEffect
        // Collection is deliberately conflated while moving and resting. Fast short words
        // form a readable group instead of repeatedly restarting the animation.
        snapshotFlow { trackLookup.at(framePosition.toLong()) to viewportWidth }.collect { (item, width) ->
            val target = viewport.follow(item.takeIf { it >= 0 }?.let(scale::wordCenter), width.toDouble(),
                pause = track.getOrNull(item)?.isPause == true)
            val offset = viewportFrom + (viewportTo - viewportFrom) * transition.value
            if (abs(target - offset) > 0.1) {
                viewportFrom = offset; viewportTo = target
                transition.snapTo(0f)
                transition.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
                delay(220) // Give the eye time to read the stationary words.
            }
        }
    }
    val position = (drag?.time ?: framePosition).coerceIn(0.0, duration.toDouble())
    val current = wordLookup.at(position.toLong())
    val displayedOffset = drag?.offset ?: (viewportFrom + (viewportTo - viewportFrom) * transition.value)
    val scroll = scale.scrollPosition(displayedOffset)
    val list = rememberLazyListState()
    LaunchedEffect(scale, scroll.index, scroll.offset) {
        list.scrollToItem(scroll.index, scroll.offset)
    }
    val currentPosition by rememberUpdatedState(position)
    val currentDisplayedOffset by rememberUpdatedState(displayedOffset)
    val currentPlaying by rememberUpdatedState(playing)
    val currentInterval by rememberUpdatedState(interval)
    val seekStart by rememberUpdatedState(onSeekStart)
    val seekProgress by rememberUpdatedState(onSeekProgress)
    val seekEnd by rememberUpdatedState(onSeekEnd)
    fun finishDrag() {
        val last = drag ?: return
        framePosition = last.time
        pendingDragTime = last.time.roundToLong()
        viewportReset = last.offset.coerceIn(0.0, scale.totalWidth)
        viewportRevision++
        drag = null
        seekEnd(last.time.roundToLong())
    }
    val description = stringResource(R.string.transcript_track)
    BoxWithConstraints(modifier.fillMaxWidth().heightIn(min = 48.dp).clipToBounds()
        .onSizeChanged { viewportWidth = it.width }
        .semantics { contentDescription = description }
        .pointerInput(scale, direction, enabled) {
            if (!enabled) return@pointerInput
            detectHorizontalDragGestures(
                onDragStart = {
                    val bounds = currentInterval.takeIf { currentPlaying }
                    val start = currentPosition.coerceIn((bounds?.start ?: 0).toDouble(),
                        (bounds?.end ?: duration).toDouble())
                    drag = TextDrag(start, currentDisplayedOffset, scale.offsetAt(start),
                        scale.offsetAt((bounds?.start ?: 0).toDouble()),
                        scale.offsetAt((bounds?.end ?: duration).toDouble()))
                    seekStart()
                },
                onHorizontalDrag = { change, amount ->
                    change.consume()
                    drag?.let { previous ->
                        val x = (previous.timelineOffset - amount * direction).coerceIn(previous.min, previous.max)
                        val time = scale.timeAt(x)
                        drag = previous.copy(time = time, offset = previous.offset + x - previous.timelineOffset, timelineOffset = x)
                        seekProgress(time.roundToLong())
                    }
                },
                onDragEnd = { finishDrag() },
                onDragCancel = { finishDrag() },
            )
        }, contentAlignment = Alignment.Center) {
        val padding = maxWidth / 2
        LazyRow(state = list, contentPadding = PaddingValues(horizontal = padding),
            modifier = Modifier.graphicsLayer { translationX = -scroll.fraction * direction },
            userScrollEnabled = false, verticalAlignment = Alignment.CenterVertically) {
            itemsIndexed(track) { _, item ->
                val word = item.word
                val index = item.wordIndex
                val selected = interval?.takeIf { it.hasMarkers }?.let { wordOverlaps(word, it.start, it.end) } == true
                if (index == null) {
                    Spacer(Modifier.width(item.pauseWidthDp.toFloat().dp).height(40.dp)
                        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                            RoundedCornerShape(4.dp)))
                } else Box {
                    Text(word.text, style = style,
                        textDecoration = if (matchedWords?.getOrNull(index) == true) TextDecoration.Underline else TextDecoration.None,
                        color = if (index == current) MaterialTheme.colorScheme.onSurface else
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.semantics { this.selected = selected }
                            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                RoundedCornerShape(4.dp))
                            .combinedClickable(
                                enabled = enabled,
                                onClick = { onWordTap?.invoke(index, currentPosition.roundToLong()) ?: onSeek(word.startMs) },
                                onLongClick = onWordLongPress?.let { handler -> { handler(index) } },
                                onLongClickLabel = stringResource(R.string.transcript_select_word))
                            .padding(horizontal = 6.dp, vertical = 8.dp))
                    val leading = dividers[index].orEmpty()
                    val trailing = if (index == words.lastIndex) dividers[words.size].orEmpty() else emptyList()
                    if (leading.isNotEmpty() || trailing.isNotEmpty()) BookmarkTextDividers(leading, trailing, Modifier.matchParentSize())
                    wordMenu(index)
                }
            }
        }
    }
}
