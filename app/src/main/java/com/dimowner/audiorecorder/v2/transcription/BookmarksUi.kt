package com.dimowner.audiorecorder.v2.transcription

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.home.formatPlaybackPosition
import com.dimowner.audiorecorder.v2.app.home.parsePlaybackPosition
import java.util.UUID

@Stable
internal class BookmarkUiState(initialList: Boolean = false, initialDraft: AudioBookmark? = null, initialNew: Boolean = false) {
    var listOpen by mutableStateOf(initialList)
    var draft by mutableStateOf(initialDraft)
    var isNew by mutableStateOf(initialNew)
    fun add(at: Long) { draft = AudioBookmark(UUID.randomUUID().toString(), at); isNew = true }
    fun edit(bookmark: AudioBookmark) { draft = bookmark; isNew = false }
    companion object {
        val Saver = listSaver<BookmarkUiState, Any>(save = {
            listOf(it.listOpen, it.draft?.id.orEmpty(), it.draft?.timeMs ?: -1L, it.draft?.comment.orEmpty(), it.isNew)
        }, restore = { BookmarkUiState(it[0] as Boolean,
            (it[1] as String).takeIf(String::isNotEmpty)?.let { id -> AudioBookmark(id, it[2] as Long, it[3] as String) }, it[4] as Boolean) })
    }
}

@Composable internal fun rememberBookmarkUiState(key: Any) = rememberSaveable(key, saver = BookmarkUiState.Saver) { BookmarkUiState() }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookmarkDialogs(ui: BookmarkUiState, state: BookmarksState, duration: Long, position: Long,
    onSeek: (Long) -> Unit, onPause: () -> Unit, onSave: (AudioBookmark, () -> Unit) -> Unit,
    onDelete: (AudioBookmark, () -> Unit) -> Unit, onRetry: () -> Unit) {
    val ordered = remember(state.bookmarks) { state.bookmarks.numberedOrder() }
    if (ui.listOpen) ModalBottomSheet(onDismissRequest = { if (!state.busy) ui.listOpen = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.75f).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.bookmarks_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(enabled = state.ready && !state.busy, onClick = { val at = position; onPause(); ui.add(at) }) {
                    Icon(Icons.Default.Add, stringResource(R.string.bookmarks_add))
                }
                IconButton(enabled = !state.busy, onClick = { ui.listOpen = false }) { Icon(Icons.Default.Close, stringResource(R.string.library_done)) }
            }
            BookmarkError(state, onRetry)
            if (state.busy || !state.ready && state.error.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.ready && ordered.isEmpty()) Text(stringResource(R.string.bookmarks_empty), Modifier.padding(vertical = 16.dp))
            LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(ordered, key = { _, item -> item.id }) { index, bookmark ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable(enabled = !state.busy) {
                            onPause(); onSeek(bookmark.timeMs); ui.listOpen = false
                        }.padding(vertical = 12.dp)) {
                            Text(stringResource(R.string.bookmark_number_time, index + 1,
                                formatPlaybackPosition(bookmark.timeMs, duration >= 3_600_000)), style = MaterialTheme.typography.titleMedium)
                            Text(bookmark.comment.ifBlank { stringResource(R.string.bookmark_no_comment) }, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(enabled = !state.busy, onClick = { onPause(); ui.edit(bookmark) }) {
                            Icon(Icons.Default.Edit, stringResource(R.string.bookmark_edit))
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
    ui.draft?.let { bookmark ->
        var time by rememberSaveable(bookmark.id) { mutableStateOf(formatPlaybackPosition(bookmark.timeMs, duration >= 3_600_000)) }
        var comment by rememberSaveable(bookmark.id) { mutableStateOf(bookmark.comment) }
        val parsed = parsePlaybackPosition(time, duration)
        AlertDialog(onDismissRequest = { if (!state.busy) ui.draft = null },
            title = { Text(stringResource(if (ui.isNew) R.string.bookmarks_add else R.string.bookmark_edit)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(time, { time = it }, enabled = !state.busy, singleLine = true,
                    label = { Text(stringResource(R.string.bookmark_time)) }, isError = parsed == null,
                    supportingText = { if (parsed == null) Text(stringResource(R.string.edit_time_invalid)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
                OutlinedTextField(comment, { comment = it.take(4000) }, enabled = !state.busy,
                    label = { Text(stringResource(R.string.bookmark_comment)) }, minLines = 2, maxLines = 5)
                BookmarkError(state, onRetry)
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!ui.isNew) TextButton(enabled = !state.busy, onClick = { onDelete(bookmark) { ui.draft = null } },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(stringResource(R.string.delete))
                }
            } },
            confirmButton = { TextButton(enabled = parsed != null && !state.busy && state.ready, onClick = {
                parsed?.let { onSave(bookmark.copy(timeMs = it, comment = comment)) { ui.draft = null } }
            }) { Text(stringResource(R.string.editor_save)) } },
            dismissButton = { TextButton(enabled = !state.busy, onClick = { ui.draft = null }) { Text(stringResource(R.string.editor_cancel)) } })
    }
}

@Composable private fun BookmarkError(state: BookmarksState, onRetry: () -> Unit) {
    if (state.error.isNotEmpty()) Column {
        Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onRetry, enabled = !state.busy) { Text(stringResource(R.string.bookmarks_retry)) }
    }
}
