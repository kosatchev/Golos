package com.dimowner.audiorecorder.v2.transcription

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.audio.PlaybackInterval
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class SearchRequest(val index: TranscriptSearchIndex, val query: String, val scope: TranscriptWordScope?)
private data class SearchResults(val request: SearchRequest, val matches: List<TranscriptMatch>, val underlined: BooleanArray)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranscriptSearchPlayer(content: SearchableTranscript, positionMs: Long, playing: Boolean,
    speed: Float, interval: PlaybackInterval?, onSeek: (Long) -> Unit,
    onSeekStart: () -> Unit, onSeekProgress: (Long) -> Unit, onSeekEnd: (Long) -> Unit,
    onPause: () -> Unit, onSelectRange: (Long, Long) -> Unit,
    enabled: Boolean = true, selectionResetKey: Int = 0, interaction: TranscriptInteractionState, bookmarks: List<AudioBookmark> = emptyList()) {
    val wordLookup = remember(content) { TranscriptWordLookup(content.timedWords) }
    var open by interaction::open
    var query by interaction::query
    var withinSelection by interaction::withinSelection
    var selectingWords by interaction::selectingWords
    var menuWord by remember { mutableIntStateOf(-1) }
    var menuMatch by remember { mutableStateOf<TranscriptMatch?>(null) }
    var active by interaction::active
    var searchAction by remember { mutableIntStateOf(0) }
    // Restoring an existing query must not seek to its first result or replace the incoming clock.
    var navigatedAction by remember { mutableIntStateOf(0) }
    var observedReset by remember { mutableIntStateOf(selectionResetKey) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val imeVisible = WindowInsets.isImeVisible
    var requestKeyboard by remember { mutableStateOf(false) }
    fun close() {
        open = false; query = ""; withinSelection = false; menuWord = -1
        focus.clearFocus(); keyboard?.hide()
    }
    BackHandler(open && !imeVisible) { close() }
    LaunchedEffect(selectionResetKey) {
        if (observedReset != selectionResetKey) {
            selectingWords = false; withinSelection = false; menuWord = -1; observedReset = selectionResetKey
        }
    }
    LaunchedEffect(enabled) { if (!enabled) { focus.clearFocus(); keyboard?.hide(); menuWord = -1 } }
    LaunchedEffect(interval?.a, interval?.b) {
        if (interval?.hasMarkers != true) { selectingWords = false; withinSelection = false }
    }
    val normalized = remember(query) { TranscriptSearchIndex.normalize(query) }
    val scope = remember(withinSelection, interval?.a, interval?.b, content) {
        if (withinSelection && content.timed && interval?.hasMarkers == true)
            transcriptWordScope(content.timedWords, interval.start, interval.end) else null
    }
    val request = remember(content, normalized, scope) { SearchRequest(content.index, normalized, scope) }
    val result by produceState<SearchResults?>(null, request, open) {
        if (!open || request.query.isEmpty()) { value = null; return@produceState }
        delay(120)
        value = withContext(Dispatchers.Default) {
            val matches = request.scope?.let { request.index.find(request.query, it) } ?: request.index.find(request.query)
            val underlined = BooleanArray(content.labels.size)
            matches.forEach { match -> for (i in match.words) underlined[i] = true }
            SearchResults(request, matches, underlined)
        }
    }
    val ready = result?.takeIf { it.request == request && open && normalized.isNotEmpty() }
    val matches = ready?.matches.orEmpty()
    val currentMatch = matches.getOrNull(active)
    fun go(index: Int) {
        if (!enabled) return
        val match = matches.getOrNull(index) ?: return
        active = index
        onPause()
        content.timedWords.getOrNull(match.firstWord)?.let { onSeek(it.startMs) }
    }
    LaunchedEffect(ready, searchAction, enabled) {
        if (ready != null && enabled) {
            active = active.coerceIn(0, (matches.size - 1).coerceAtLeast(0))
            if (navigatedAction != searchAction) {
                navigatedAction = searchAction
                if (matches.isNotEmpty()) go(0)
            }
        }
    }
    fun choose(next: TranscriptWordSelection) {
        if (!enabled) return
        val bounds = next.bounds(content.timedWords) ?: return
        focus.clearFocus(); keyboard?.hide()
        selectingWords = true
        onSelectRange(bounds.first, bounds.second)
    }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val availableWidth = (maxWidth - 16.dp).coerceAtLeast(48.dp)
        val fieldWidth by animateDpAsState(if (open) availableWidth else 48.dp,
            MaterialTheme.motionScheme.defaultSpatialSpec(), label = "transcriptSearchWidth")
        val leadingSpace by animateDpAsState(if (open) 0.dp else 56.dp,
            MaterialTheme.motionScheme.defaultSpatialSpec(), label = "transcriptSearchGutter")
        Column(Modifier.fillMaxWidth()) {
            AnimatedVisibility(visible = open,
                enter = expandVertically(animationSpec = spatial, expandFrom = Alignment.Top) + fadeIn(effects),
                exit = shrinkVertically(animationSpec = spatial, shrinkTowards = Alignment.Top) + fadeOut(effects)) {
                Column(Modifier.fillMaxWidth()) {
                    OutlinedTextField(query, { next ->
                        if (TranscriptSearchIndex.normalize(next) != normalized) searchAction++
                        query = next
                    }, modifier = Modifier.padding(horizontal = 8.dp)
                        .width(fieldWidth.coerceIn(48.dp, availableWidth)).focusRequester(requester),
                        enabled = open && enabled, singleLine = true,
                        placeholder = { Text(stringResource(R.string.transcript_search)) },
                        // The persistent button below occupies this slot in both states.
                        leadingIcon = { Spacer(Modifier.size(48.dp)) },
                        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = ""; searchAction++ }) {
                            Icon(Icons.Outlined.Close, stringResource(R.string.transcript_search_clear))
                        } },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); keyboard?.hide() }))
                    LaunchedEffect(open, enabled, requestKeyboard) { if (open && enabled && requestKeyboard) { requester.requestFocus(); keyboard?.show(); requestKeyboard = false } }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (content.timed && interval?.hasMarkers == true) FilterChip(
                            selected = withinSelection,
                            enabled = enabled,
                            onClick = { withinSelection = !withinSelection; searchAction++ },
                            label = { Text(stringResource(if (withinSelection) R.string.transcript_search_selection else R.string.transcript_search_all),
                                maxLines = 1, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.widthIn(max = 144.dp))
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { go(if (active > 0) active - 1 else matches.lastIndex) }, enabled = enabled && matches.isNotEmpty()) {
                            Icon(Icons.Outlined.KeyboardArrowUp, stringResource(R.string.transcript_search_previous))
                        }
                        Text(if (normalized.isEmpty()) "" else if (ready == null) "…" else
                            stringResource(R.string.transcript_search_count, if (matches.isEmpty()) 0 else active + 1, matches.size))
                        IconButton(onClick = { go((active + 1) % matches.size) }, enabled = enabled && matches.isNotEmpty()) {
                            Icon(Icons.Outlined.KeyboardArrowDown, stringResource(R.string.transcript_search_next))
                        }
                    }
                    if (ready != null && matches.isEmpty()) Text(stringResource(R.string.transcript_search_no_matches),
                        Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
                    if (!content.timed) {
                        Text(stringResource(R.string.transcript_search_no_timing), Modifier.padding(horizontal = 12.dp),
                            style = MaterialTheme.typography.bodySmall)
                        PlainSearchReader(content, currentMatch)
                    }
                }
            }
            if (content.timed) Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(leadingSpace.coerceIn(0.dp, 56.dp)))
                TimedTextTrack(content.timedWords, positionMs, playing, speed, interval,
                    onSeek, onSeekStart = onSeekStart, onSeekProgress = onSeekProgress, onSeekEnd = onSeekEnd,
                    modifier = Modifier.weight(1f), matchedWords = ready?.underlined, enabled = enabled,
                    onWordTap = { word, position ->
                        if (selectingWords) interval?.let { bounds ->
                            transcriptBoundaryAtWord(content.timedWords, word, position, bounds, wordLookup.at(position))?.let {
                                onSelectRange(it.first, it.second)
                            }
                        } else onSeek(content.timedWords[word].startMs)
                    },
                    onWordLongPress = { word ->
                        choose(TranscriptWordSelection(word))
                        val match = currentMatch?.takeIf { word in it.words } ?: matches.firstOrNull { word in it.words }
                        if (match != null && match.firstWord < match.lastWord) { menuWord = word; menuMatch = match }
                    },
                    bookmarks = bookmarks,
                    wordMenu = { word ->
                        if (menuWord == word) DropdownMenu(expanded = true, onDismissRequest = { menuWord = -1 }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.transcript_search_select_match)) },
                                onClick = {
                                    menuMatch?.let { choose(TranscriptWordSelection(it.firstWord, it.lastWord)) }
                                    menuWord = -1
                                })
                        }
                    })
            } else AnimatedVisibility(!open,
                enter = expandVertically(spatial) + fadeIn(effects), exit = shrinkVertically(spatial) + fadeOut(effects)) {
                Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 64.dp), contentAlignment = Alignment.CenterStart) {
                    Text(stringResource(R.string.transcript_search), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        IconButton(onClick = { if (open) close() else { requestKeyboard = true; open = true; onPause() } }, enabled = enabled,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 4.dp).size(48.dp)) {
            Crossfade(open, animationSpec = effects, label = "transcriptSearchIcon") { expanded ->
                Icon(if (expanded) Icons.AutoMirrored.Filled.ArrowBack else Icons.Outlined.Search,
                    stringResource(if (expanded) R.string.transcript_search_close else R.string.transcript_search))
            }
        }
    }
}

@Composable
private fun PlainSearchReader(content: SearchableTranscript, match: TranscriptMatch?) {
    val range = match?.let { content.plainRanges[it.firstWord].first..content.plainRanges[it.lastWord].last }
    val text = remember(content, range) { buildAnnotatedString {
        append(content.text)
        if (range != null) addStyle(SpanStyle(textDecoration = TextDecoration.Underline), range.first, range.last + 1)
    } }
    val scroll = rememberScrollState()
    var layout by remember(content) { mutableStateOf<TextLayoutResult?>(null) }
    LaunchedEffect(range, layout?.size) {
        if (range != null) layout?.let {
            scroll.animateScrollTo(it.getBoundingBox(range.first).top.toInt().coerceIn(0, scroll.maxValue))
        }
    }
    SelectionContainer {
        Text(text, modifier = Modifier.fillMaxWidth().heightIn(max = 160.dp)
            .verticalScroll(scroll).padding(12.dp), onTextLayout = { layout = it },
            style = MaterialTheme.typography.bodyMedium)
    }
}
