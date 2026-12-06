package com.dimowner.audiorecorder.v2.transcription

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.dimowner.audiorecorder.R
import kotlinx.coroutines.*

data class TranscriptFileReplacement(val recordId: Long, val file: TranscriptFileSaveResult.Conflict)

private enum class RecognitionAction { START, CANCEL, READ, COLLAPSE }

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun TranscriptionRecordAction(status: TranscriptStatus?, enabled: Boolean, onRead: () -> Unit, onStart: () -> Unit, onCancel: () -> Unit,
    expanded: Boolean = false) {
    val active = status?.active == true
    val ready = status?.state == Transcript.DONE
    val description = stringResource(when { ready && expanded -> R.string.transcription_collapse; ready -> R.string.transcription_read; active -> R.string.transcription_cancel; else -> R.string.transcription_recognize })
    val action = when { ready && expanded -> RecognitionAction.COLLAPSE; ready -> RecognitionAction.READ
        active -> RecognitionAction.CANCEL; else -> RecognitionAction.START }
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(description) } }, state = rememberTooltipState()) {
        IconButton(onClick = when { ready -> onRead; active -> onCancel; else -> onStart }, enabled = enabled || active,
            modifier = Modifier.semantics { contentDescription = description }) {
            Crossfade(action, animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(), label = "recognitionAction") { shown ->
                when (shown) {
                    RecognitionAction.COLLAPSE -> Icon(Icons.Outlined.ExpandLess, null, tint = MaterialTheme.colorScheme.primary)
                    RecognitionAction.READ -> Icon(Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    RecognitionAction.CANCEL -> Icon(Icons.Outlined.Close, null, tint = MaterialTheme.colorScheme.error)
                    RecognitionAction.START -> Icon(painterResource(R.drawable.ic_transcribe), null, tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExpandableTranscriptPanel(expanded: Boolean, id: Long, name: String, vm: TranscriptionPresentation, modifier: Modifier = Modifier,
    searchQuery: String = "", selectedMatch: Int = 0, matchTime: Long? = null, onPlayMatch: (Long) -> Unit = {}) {
    AnimatedVisibility(visible = expanded, modifier = modifier,
        enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>(), expandFrom = Alignment.Top) +
            fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
        exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>(), shrinkTowards = Alignment.Top) +
            fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec())) {
        TranscriptTextPanel(id, name, vm, enabled = expanded, searchQuery = searchQuery, selectedMatch = selectedMatch, matchTime = matchTime, onPlayMatch = onPlayMatch)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranscriptTextPanel(id: Long, name: String, vm: TranscriptionPresentation, enabled: Boolean = true,
    searchQuery: String = "", selectedMatch: Int = 0, matchTime: Long? = null, onPlayMatch: (Long) -> Unit = {}) {
    var text by remember(id) { mutableStateOf<String?>(null) }
    var failed by remember(id) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val documentFlow = remember(id, vm) { vm.observeTranscript(id) }
    val document by documentFlow.collectAsStateWithLifecycle(initialValue = null)
    LaunchedEffect(id, document?.text, document?.alignmentJson, document?.sidecarPath, document?.fileError) {
        try { text = vm.read(id); failed = false } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { failed = true }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) vm.saveText(id, uri)
    }
    Column(Modifier.fillMaxWidth().animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()).padding(bottom = 12.dp)) {
        if (text == null && !failed) LinearProgressIndicator(Modifier.fillMaxWidth())
        text?.let {
            TranscriptReadingArea(it, searchQuery, selectedMatch)
            Row(Modifier.padding(horizontal = 8.dp)) {
                if (matchTime != null && searchQuery.isNotBlank()) TextButton(onClick = { onPlayMatch(matchTime) }, enabled = enabled) {
                    Text("▶ " + com.dimowner.audiorecorder.util.TimeUtils.formatTimeIntervalHourMinSec2(matchTime))
                }
                TranscriptIconAction(stringResource(R.string.transcription_share), { vm.export(context, id, name) }, enabled) { Icon(Icons.Outlined.Share, stringResource(R.string.transcription_share)) }
                TranscriptIconAction(stringResource(R.string.transcription_save), { save.launch("$name.txt") }, enabled) { Icon(Icons.Outlined.SaveAlt, stringResource(R.string.transcription_save)) }
            }
        }
        if (failed) Text(stringResource(R.string.transcription_export_failed), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun TranscriptReadingArea(text: String, searchQuery: String = "", selectedMatch: Int = 0) {
    val ranges by produceState<List<IntRange>>(emptyList(), text, searchQuery) {
        value = if (searchQuery.isBlank()) emptyList() else withContext(Dispatchers.Default) {
            val searchable = SearchableTranscript(text)
            searchable.index.find(searchQuery).map { searchable.plainRanges[it.firstWord].first..searchable.plainRanges[it.lastWord].last }
        }
    }
    val selected = ranges.getOrNull(selectedMatch)
    var layout by remember(text) { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val matchColor = MaterialTheme.colorScheme.secondaryContainer
    val currentColor = MaterialTheme.colorScheme.primaryContainer
    val highlighted = remember(text, ranges, selectedMatch, matchColor, currentColor) { androidx.compose.ui.text.buildAnnotatedString {
        append(text)
        ranges.forEachIndexed { index, range ->
            addStyle(androidx.compose.ui.text.SpanStyle(background = if (index == selectedMatch)
                currentColor else matchColor, fontWeight = if (index == selectedMatch) androidx.compose.ui.text.font.FontWeight.Bold else null), range.first, range.last + 1)
        }
    } }

    val scroll = rememberScrollState()
    LaunchedEffect(selected, layout?.size) {
        if (selected != null) layout?.let {
            scroll.animateScrollTo((it.getBoundingBox(selected.first).top.toInt() - scroll.viewportSize / 3).coerceIn(0, scroll.maxValue))
        }
    }
    val accent = MaterialTheme.colorScheme.primary.copy(alpha = 0.07f)
    val thumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    Box(Modifier.fillMaxWidth().background(accent).heightIn(min = 48.dp, max = 280.dp)) {
        SelectionContainer {
            Text(if (text.isBlank()) androidx.compose.ui.text.AnnotatedString(stringResource(R.string.transcription_no_speech)) else highlighted, onTextLayout = { layout = it },
                modifier = Modifier.fillMaxWidth().verticalScroll(scroll).padding(start = 12.dp, end = 20.dp, top = 10.dp, bottom = 10.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        if (scroll.maxValue > 0) Canvas(Modifier.matchParentSize().padding(end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            val viewport = scroll.viewportSize.toFloat()
            val fraction = viewport / (viewport + scroll.maxValue).coerceAtLeast(1f)
            val height = (size.height * fraction).coerceIn(16.dp.toPx().coerceAtMost(size.height), size.height)
            val y = (size.height - height) * scroll.value.toFloat() / scroll.maxValue
            drawRoundRect(thumbColor, Offset(size.width - 2.dp.toPx(), y), Size(2.dp.toPx(), height), CornerRadius(1.dp.toPx()))
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun TranscriptIconAction(label: String, onClick: () -> Unit, enabled: Boolean = true, icon: @Composable () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        IconButton(onClick = onClick, enabled = enabled) { icon() }
    }
}

@Composable
fun RecordTranscript(id: Long, vm: TranscriptionPresentation?, content: @Composable (TranscriptStatus?) -> Unit) {
    val flow = remember(id, vm) { vm?.observeStatus(id) }
    val status = flow?.collectAsStateWithLifecycle(initialValue = null)?.value
    content(status)
}

@Composable
fun TranscriptionQueueStrip(vm: TranscriptionPresentation?) {
    if (vm == null) return
    TranscriptFileReplacementDialog(vm)
    val state by vm.overview.collectAsStateWithLifecycle()
    val context = LocalContext.current
    if (state.showDiagnostics) TextButton(onClick = { vm.exportDiagnostics(context) }) { Text(stringResource(R.string.transcription_diagnostics)) }
    state.progress?.let { progress ->
        if (state.preparing) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(2.dp))
    }
}

@Composable
private fun TranscriptFileReplacementDialog(vm: TranscriptionPresentation) {
    val replacement = vm.fileReplacement ?: return
    AlertDialog(onDismissRequest = vm::dismissFileReplacement,
        title = { Text(stringResource(R.string.transcription_replace_title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.transcription_replace_help, replacement.file.fileName))
            TextButton(onClick = vm::keepExistingFile) {
                Text(stringResource(R.string.transcription_keep_existing))
            }
        } },
        confirmButton = { TextButton(onClick = vm::replaceFile) {
            Text(stringResource(R.string.transcription_replace_file))
        } },
        dismissButton = { TextButton(onClick = vm::dismissFileReplacement) { Text(stringResource(R.string.editor_cancel)) } })
}

@Composable
fun TranscriptionQueueSettings(vm: TranscriptionPresentation?, enabled: Boolean) {
    if (vm == null) return
    val state by vm.overview.collectAsStateWithLifecycle()
    SpeechSettingsButton(enabled && !state.active)
}

@Composable
fun TranscriptionCancelButton(vm: TranscriptionPresentation?) {
    if (vm == null) return
    val state by vm.overview.collectAsStateWithLifecycle()
    if (state.active) IconButton(onClick = vm::cancelAll) {
        Icon(painterResource(R.drawable.ic_stop), stringResource(R.string.transcription_cancel_all))
    }
}


@Composable
fun RecognizeAgainDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.transcription_recognize_again)) },
        text = { Text(stringResource(R.string.transcription_recognize_again_help)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.transcription_recognize)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.editor_cancel)) } })
}
