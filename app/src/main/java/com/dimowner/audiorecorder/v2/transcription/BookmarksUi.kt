package com.dimowner.audiorecorder.v2.transcription

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.components.BookmarkFlag
import com.dimowner.audiorecorder.v2.app.home.formatPlaybackPosition
import com.dimowner.audiorecorder.v2.app.home.parsePlaybackPosition
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.UUID

@Stable
internal class BookmarkUiState(initialList: Boolean = false, initialDraft: AudioBookmark? = null, initialNew: Boolean = false) {
    var listOpen by mutableStateOf(initialList)
    var draft by mutableStateOf(initialDraft)
    var isNew by mutableStateOf(initialNew)
    var selectedIds by mutableStateOf<Set<String>>(emptySet())
    var groupIds by mutableStateOf<Set<String>?>(null)
    var focusedId by mutableStateOf<String?>(null)
    fun add(at: Long, caption: String = "") { draft = AudioBookmark(UUID.randomUUID().toString(), at, caption); isNew = true }
    fun edit(bookmark: AudioBookmark) { draft = bookmark; isNew = false }
    fun group(bookmarks: List<AudioBookmark>) { groupIds = bookmarks.map { it.id }.toSet(); listOpen = true; selectedIds = emptySet() }
    fun close() { listOpen = false; selectedIds = emptySet(); groupIds = null }
    fun toggle(id: String) { selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id }
    companion object {
        val Saver = listSaver<BookmarkUiState, Any>(save = {
            listOf(it.listOpen, it.draft?.id.orEmpty(), it.draft?.timeMs ?: -1L, it.draft?.comment.orEmpty(), it.isNew,
                ArrayList(it.selectedIds), ArrayList(it.groupIds.orEmpty()), it.groupIds != null, it.focusedId.orEmpty())
        }, restore = { BookmarkUiState(it[0] as Boolean,
            (it[1] as String).takeIf(String::isNotEmpty)?.let { id -> AudioBookmark(id, it[2] as Long, it[3] as String) }, it[4] as Boolean).apply {
                selectedIds = (it.getOrNull(5) as? List<*>)?.filterIsInstance<String>()?.toSet().orEmpty()
                groupIds = if (it.getOrNull(7) == true) (it.getOrNull(6) as? List<*>)?.filterIsInstance<String>()?.toSet() else null
                focusedId = (it.getOrNull(8) as? String)?.takeIf(String::isNotEmpty)
            } })
    }
}

@Composable internal fun rememberBookmarkUiState(key: Any) = androidx.compose.runtime.key(key) {
    rememberSaveable(saver = BookmarkUiState.Saver) { BookmarkUiState() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookmarkDialogs(ui: BookmarkUiState, state: BookmarksState, duration: Long, position: Long,
    onSeek: (Long) -> Unit, onPause: () -> Unit, onRetry: () -> Unit,
    onCreate: (AudioBookmark, () -> Unit) -> Unit,
    onBatch: (BookmarkBatch, () -> Unit) -> Unit,
    onAutomatic: (Set<String>) -> Unit, onConfirmAutomatic: () -> Unit, onDismissAutomatic: () -> Unit) {
    val ordered = remember(state.bookmarks) { state.bookmarks.numberedOrder() }
    val numbers = remember(ordered) { ordered.mapIndexed { index, mark -> mark.id to (index + 1).toString() }.toMap() }
    val visible = remember(ordered, ui.groupIds) { ordered.filter { ui.groupIds == null || it.id in ui.groupIds!! } }
    val chosen = remember(ordered, ui.selectedIds) { ordered.filter { it.id in ui.selectedIds } }
    var deleteJson by rememberSaveable(state.recordId) { mutableStateOf("") }
    var manualJson by rememberSaveable(state.recordId) { mutableStateOf("") }
    val edits = rememberSaveable(state.recordId, saver = mapSaver<SnapshotStateMap<String, String>>(
        save = { it.toMap() }, restore = { saved -> mutableStateMapOf<String, String>().apply { saved.forEach { (key, value) -> put(key, value as String) } } })) {
        mutableStateMapOf<String, String>()
    }
    fun encode(bookmarks: List<AudioBookmark>) = Gson().toJson(bookmarks)
    fun decode(json: String): List<AudioBookmark> = Gson().fromJson(json, object : TypeToken<List<AudioBookmark>>() {}.type)
    LaunchedEffect(ordered) {
        val valid = ordered.map { it.id }.toSet()
        ui.selectedIds = ui.selectedIds.intersect(valid)
        if (ui.focusedId !in valid) ui.focusedId = null
    }
    if (ui.listOpen) ModalBottomSheet(onDismissRequest = {
        if (!state.busy) { if (ui.selectedIds.isNotEmpty()) ui.selectedIds = emptySet() else ui.close() }
    }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        BackHandler(ui.selectedIds.isNotEmpty() && !state.busy) { ui.selectedIds = emptySet() }
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.75f).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(when {
                    ui.selectedIds.isNotEmpty() -> stringResource(R.string.bookmarks_selected, chosen.size)
                    ui.groupIds != null -> stringResource(R.string.bookmarks_group, visible.size)
                    else -> stringResource(R.string.bookmarks_title)
                }, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                val automaticLabel = stringResource(if (chosen.isEmpty()) R.string.bookmarks_auto else R.string.bookmarks_update)
                BookmarkActionButton(Icons.Default.AutoFixHigh, automaticLabel,
                    enabled = state.ready && !state.busy && visible.isNotEmpty()) {
                    onAutomatic((if (chosen.isEmpty()) visible else chosen).map { it.id }.toSet())
                }
                IconButton(enabled = state.ready && !state.busy, onClick = {
                    onPause(); ui.add(position, state.captions?.caption(position).orEmpty())
                }) { Icon(Icons.Default.Add, stringResource(R.string.bookmarks_add)) }
                IconButton(enabled = !state.busy, onClick = { ui.close() }) { Icon(Icons.Default.Close, stringResource(R.string.library_done)) }
            }
            BookmarkError(state, onRetry)
            if (state.notice.isNotEmpty()) Text(state.notice, style = MaterialTheme.typography.bodySmall)
            if (state.busy || !state.ready && state.error.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (ui.groupIds != null) {
                Text(stringResource(R.string.bookmarks_choose_move), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { ui.groupIds = null; ui.selectedIds = emptySet() }) { Text(stringResource(R.string.bookmarks_show_all)) }
            }
            AnimatedVisibility(visible = chosen.isNotEmpty(),
                enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>(), expandFrom = Alignment.Top) +
                    fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>(), shrinkTowards = Alignment.Top) +
                    fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec())) {
                val actionsEnabled = !state.busy && chosen.isNotEmpty()
                Row {
                    BookmarkActionButton(Icons.Default.SelectAll, stringResource(R.string.bookmarks_select_all), actionsEnabled) {
                        ui.selectedIds = visible.map { it.id }.toSet()
                    }
                    BookmarkActionButton(Icons.Default.Deselect, stringResource(R.string.bookmarks_clear_selection), actionsEnabled) {
                        ui.selectedIds = emptySet()
                    }
                    BookmarkActionButton(Icons.Default.DeleteOutline, stringResource(R.string.delete), actionsEnabled) {
                        deleteJson = encode(chosen)
                    }
                    BookmarkActionButton(Icons.Default.EditNote, stringResource(R.string.bookmarks_manual), actionsEnabled) {
                        edits.clear(); chosen.forEach { edits[it.id] = it.comment }; manualJson = encode(chosen)
                    }
                }
            }
            if (state.captions == null) Text(stringResource(R.string.bookmarks_need_alignment), style = MaterialTheme.typography.bodySmall)
            if (state.ready && visible.isEmpty()) Text(stringResource(R.string.bookmarks_empty), Modifier.padding(vertical = 16.dp))
            LazyColumn(Modifier.weight(1f)) {
                items(visible, key = { it.id }) { bookmark ->
                    Column(Modifier.animateItem(
                        fadeInSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                        placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>(),
                        fadeOutSpec = MaterialTheme.motionScheme.defaultEffectsSpec())) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            BookmarkFlag(bookmark.id, numbers.getValue(bookmark.id), Modifier.padding(end = 12.dp))
                            Column(Modifier.weight(1f).semantics { selected = bookmark.id in ui.selectedIds }
                                .combinedClickable(enabled = !state.busy,
                                    onLongClick = { onPause(); ui.toggle(bookmark.id) },
                                    onClick = {
                                        if (ui.selectedIds.isNotEmpty()) ui.toggle(bookmark.id)
                                        else { onPause(); ui.focusedId = bookmark.id; onSeek(bookmark.timeMs); ui.close() }
                                    }).padding(vertical = 12.dp)) {
                                Text(formatPlaybackPosition(bookmark.timeMs, duration >= 3_600_000), style = MaterialTheme.typography.titleMedium)
                                Text(bookmark.comment.ifBlank { stringResource(R.string.bookmark_no_comment) }, style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (ui.selectedIds.isNotEmpty()) Checkbox(bookmark.id in ui.selectedIds, enabled = !state.busy,
                                modifier = Modifier.semantics { contentDescription = "${formatPlaybackPosition(bookmark.timeMs, duration >= 3_600_000)}, ${bookmark.comment}" },
                                onCheckedChange = { ui.toggle(bookmark.id) })
                            else IconButton(enabled = !state.busy, onClick = { onPause(); ui.edit(bookmark) }) {
                                Icon(Icons.Default.Edit, stringResource(R.string.bookmark_edit))
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
    if (deleteJson.isNotEmpty()) {
        val original = remember(deleteJson) { decode(deleteJson) }
        AlertDialog(onDismissRequest = { if (!state.busy) deleteJson = "" },
            title = { Text(stringResource(R.string.delete)) }, text = { Column { Text(stringResource(R.string.bookmarks_delete_confirm, original.size)); BookmarkError(state, onRetry) } },
            confirmButton = { TextButton(enabled = !state.busy, onClick = {
                onBatch(BookmarkBatch(original, deleteIds = original.map { it.id }.toSet())) { deleteJson = ""; ui.selectedIds = emptySet() }
            }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(enabled = !state.busy, onClick = { deleteJson = "" }) { Text(stringResource(R.string.editor_cancel)) } })
    }
    if (manualJson.isNotEmpty()) {
        val original = remember(manualJson) { decode(manualJson) }
        AlertDialog(onDismissRequest = { if (!state.busy) manualJson = "" }, title = { Text(stringResource(R.string.bookmarks_manual)) },
            text = { Column { BookmarkError(state, onRetry); LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(original, key = { it.id }) { bookmark ->
                    OutlinedTextField(edits[bookmark.id] ?: bookmark.comment, { edits[bookmark.id] = it.take(4000) }, enabled = !state.busy,
                        label = { Text(formatPlaybackPosition(bookmark.timeMs, duration >= 3_600_000)) }, minLines = 2)
                }
            } } }, confirmButton = { TextButton(enabled = !state.busy, onClick = {
                onBatch(BookmarkBatch(original, comments = original.associate { it.id to (edits[it.id] ?: it.comment) })) { manualJson = "" }
            }) { Text(stringResource(R.string.editor_save)) } },
            dismissButton = { TextButton(enabled = !state.busy, onClick = { manualJson = "" }) { Text(stringResource(R.string.editor_cancel)) } })
    }
    state.automaticPlan?.let { plan ->
        AlertDialog(onDismissRequest = onDismissAutomatic, title = { Text(stringResource(R.string.bookmarks_replace_title)) },
            text = { Column {
                Text(pluralStringResource(R.plurals.bookmarks_replace_confirm, plan.overwriteCount, plan.overwriteCount))
                BookmarkError(state, onRetry)
            } }, confirmButton = { TextButton(enabled = !state.busy, onClick = onConfirmAutomatic) { Text(stringResource(R.string.bookmarks_update)) } },
            dismissButton = { TextButton(enabled = !state.busy, onClick = onDismissAutomatic) { Text(stringResource(R.string.editor_cancel)) } })
    }
    ui.draft?.let { bookmark ->
        var time by rememberSaveable(bookmark.id) { mutableStateOf(formatPlaybackPosition(bookmark.timeMs, duration >= 3_600_000)) }
        var comment by rememberSaveable(bookmark.id) { mutableStateOf(bookmark.comment) }
        var commentTouched by rememberSaveable(bookmark.id) { mutableStateOf(false) }
        val parsed = parsePlaybackPosition(time, duration)
        LaunchedEffect(parsed, state.captions) {
            if (ui.isNew && !commentTouched && parsed != null) comment = state.captions?.caption(parsed).orEmpty()
        }
        AlertDialog(onDismissRequest = { if (!state.busy) ui.draft = null },
            title = { Text(stringResource(if (ui.isNew) R.string.bookmarks_add else R.string.bookmark_edit)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(time, { time = it }, enabled = !state.busy, singleLine = true,
                    label = { Text(stringResource(R.string.bookmark_time)) }, isError = parsed == null,
                    supportingText = { if (parsed == null) Text(stringResource(R.string.edit_time_invalid)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
                OutlinedTextField(comment, { commentTouched = true; comment = it.take(4000) }, enabled = !state.busy,
                    label = { Text(stringResource(R.string.bookmark_comment)) }, minLines = 2, maxLines = 5)
                BookmarkError(state, onRetry)
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!ui.isNew) TextButton(enabled = !state.busy, onClick = { onBatch(BookmarkBatch(listOf(bookmark), deleteIds = setOf(bookmark.id))) { ui.draft = null } },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(stringResource(R.string.delete)) }
            } }, confirmButton = { TextButton(enabled = parsed != null && !state.busy && state.ready, onClick = {
                parsed?.let { at ->
                    if (ui.isNew) onCreate(bookmark.copy(timeMs = at, comment = comment)) { ui.draft = null }
                    else onBatch(BookmarkBatch(listOf(bookmark), comments = mapOf(bookmark.id to comment), times = mapOf(bookmark.id to at))) { ui.draft = null }
                }
            }) { Text(stringResource(R.string.editor_save)) } },
            dismissButton = { TextButton(enabled = !state.busy, onClick = { ui.draft = null }) { Text(stringResource(R.string.editor_cancel)) } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookmarkActionButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        IconButton(enabled = enabled, onClick = onClick) { Icon(icon, label) }
    }
}

@Composable private fun BookmarkError(state: BookmarksState, onRetry: () -> Unit) {
    if (state.error.isNotEmpty()) Column {
        Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onRetry, enabled = !state.busy) { Text(stringResource(R.string.bookmarks_retry)) }
    }
}
