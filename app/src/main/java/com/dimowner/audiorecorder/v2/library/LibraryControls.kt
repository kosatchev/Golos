package com.dimowner.audiorecorder.v2.library

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.net.toUri
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowRight
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderSpecial
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.settings.PreferenceRow
import com.dimowner.audiorecorder.v2.app.settings.PreferenceSegments
import com.dimowner.audiorecorder.v2.app.settings.PreferenceOption
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class LibraryViewModel @Inject constructor(
    application: Application,
    val library: LibraryRepository,
) : AndroidViewModel(application) {
    var error by mutableStateOf("")
        private set
    private fun action(refresh: Boolean = true, onComplete: (Boolean) -> Unit = {}, block: suspend () -> Unit) {
        viewModelScope.launch {
            var completed = false
            try {
                withContext(Dispatchers.IO) { block() }
                completed = true
                if (refresh && !LibraryService.request(getApplication())) error = getApplication<Application>().getString(R.string.library_error)
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) {
                error = getApplication<Application>().getString(when (failure) {
                    is LibraryMigrationPending -> R.string.library_migration_pending
                    is LibraryFolderNotEmpty -> R.string.library_folder_not_empty
                    is LibraryFolderInUse -> R.string.library_folder_in_use
                    else -> R.string.library_error
                })
            } finally {
                onComplete(completed)
            }
        }
    }
    fun chooseRoot(uri: Uri) = action {
        getApplication<Application>().contentResolver.takePersistableUriPermission(uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        library.selectRoot(uri.toString())
    }
    fun refresh() { LibraryService.request(getApplication()) }
    fun selectFolder(uri: String?) = action(refresh = false) { library.selectFolder(uri) }
    fun showPendingOnly(enabled: Boolean) = action(refresh = false) { library.showPendingOnly(enabled) }
    fun setMode(enabled: Boolean) = action(refresh = false) { library.setExternalMode(enabled) }
    fun createFolder(parent: String, name: String, onComplete: (Boolean) -> Unit) =
        action(onComplete = onComplete) { library.createFolder(parent, name) }
    fun deleteFolder(uri: String, onComplete: (Boolean) -> Unit) =
        action(onComplete = onComplete) { library.deleteEmptyFolder(uri) }
    fun move(ids: List<Long>, folder: String, onComplete: (Boolean) -> Unit) =
        action(onComplete = onComplete) { library.moveRecords(ids, folder) }
    fun recordInto(folder: String) = action(refresh = false) { library.useRecordingFolder(folder) }
    fun dismissError() { error = "" }
}

@Composable
fun LibraryStorageSettings(onChanged: () -> Unit = {}) {
    if (LocalInspectionMode.current) {
        PreferenceRow(stringResource(R.string.settings_storage_folder), value = stringResource(R.string.settings_storage_internal), icon = R.drawable.ic_folder_open)
        return
    }
    val vm: LibraryViewModel = hiltViewModel()
    val snapshot by vm.library.snapshot.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::chooseRoot) }
    var showFolders by remember { mutableStateOf(false) }
    LaunchedEffect(snapshot.revision) { onChanged() }
    PreferenceSegments(stringResource(R.string.settings_storage), snapshot.externalMode, listOf(
        PreferenceOption(false, stringResource(R.string.settings_storage_internal)),
        PreferenceOption(true, stringResource(R.string.settings_storage_external))), enabled = !snapshot.busy,
        onSelect = { external -> if (external && snapshot.rootUri.isBlank()) picker.launch(null) else vm.setMode(external) })
    val target = snapshot.folders.firstOrNull { it.uri == snapshot.recordingFolder }
    val value = if (snapshot.externalMode) target?.let(::folderLabel)
        ?: rootLabel(snapshot.recordingFolder.ifEmpty { snapshot.rootUri }) else stringResource(R.string.settings_storage_internal)
    PreferenceRow(stringResource(R.string.settings_storage_folder), value = value, icon = R.drawable.ic_folder_open,
        enabled = !snapshot.busy, onClick = if (snapshot.externalMode) ({ showFolders = true }) else null)
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { picker.launch(null) }, enabled = !snapshot.busy) { Text(stringResource(R.string.library_choose)) }
        TextButton(onClick = vm::refresh, enabled = !snapshot.busy) { Text(stringResource(R.string.library_refresh)) }
    }
    if (snapshot.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
    if (snapshot.message.isNotBlank()) Text(snapshot.message, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall)
    if (showFolders) FolderDialog(vm, snapshot.recordingFolder.ifBlank { snapshot.rootUri },
        onDismiss = { showFolders = false }, onSelect = { vm.recordInto(it); showFolders = false })
    if (vm.error.isNotBlank()) AlertDialog(onDismissRequest = vm::dismissError, text = { Text(vm.error) },
        confirmButton = { TextButton(onClick = vm::dismissError) { Text(stringResource(R.string.library_done)) } })
}

@Composable
fun LibraryControls(settings: Boolean = false, onChanged: () -> Unit = {}) {
    if (settings) { LibraryStorageSettings(onChanged); return }
    if (LocalInspectionMode.current) return
    val vm: LibraryViewModel = hiltViewModel()
    val snapshot by vm.library.snapshot.collectAsStateWithLifecycle()
    val folder by vm.library.selectedFolder.collectAsStateWithLifecycle()
    val pending by vm.library.pendingOnly.collectAsStateWithLifecycle()
    var showTree by remember { mutableStateOf(false) }
    LaunchedEffect(snapshot.revision, folder, pending) { onChanged() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = folder == null && !pending, onClick = { vm.selectFolder(null) }, label = { Text(stringResource(R.string.library_all)) })
            FilterChip(selected = folder == "" && !pending, onClick = { vm.selectFolder("") }, label = { Text(stringResource(R.string.library_private)) })
            FilterChip(selected = pending, onClick = { vm.showPendingOnly(!pending) },
                label = { Text(stringResource(R.string.library_pending)) })
            TextButton(onClick = { showTree = true }, enabled = snapshot.folders.isNotEmpty()) {
                Icon(Icons.Default.Folder, null, Modifier.size(18.dp)); Text(stringResource(R.string.library_new_folder))
            }
            TextButton(onClick = vm::refresh, enabled = !snapshot.busy) { Text(stringResource(R.string.library_refresh)) }
        }
        val target = snapshot.folders.firstOrNull { it.uri == snapshot.recordingFolder }
        Text(stringResource(R.string.library_target, if (snapshot.externalMode) target?.let(::folderLabel)
            ?: rootLabel(snapshot.recordingFolder.ifEmpty { snapshot.rootUri }) else stringResource(R.string.library_private)),
            style = MaterialTheme.typography.bodySmall)
        snapshot.folders.firstOrNull { it.uri == folder }?.let { Text(folderLabel(it), style = MaterialTheme.typography.bodyMedium) }
        if (snapshot.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (snapshot.message.isNotEmpty()) Text(snapshot.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    if (showTree) FolderDialog(vm, folder?.takeIf { it.isNotEmpty() } ?: snapshot.recordingFolder, createOnly = true,
        onDismiss = { showTree = false }, onSelect = {})
    if (vm.error.isNotEmpty()) AlertDialog(onDismissRequest = vm::dismissError, text = { Text(vm.error) },
        confirmButton = { TextButton(onClick = vm::dismissError) { Text(stringResource(R.string.library_done)) } })
}

@Composable
fun LibraryRecordStatus(recordId: Long) {
    if (LocalInspectionMode.current) return
    val vm: LibraryViewModel = hiltViewModel()
    val snapshot by vm.library.snapshot.collectAsStateWithLifecycle()
    val entry = snapshot.entries[recordId]
    var showDetails by remember { mutableStateOf(false) }
    val pending = entry != null && (entry.state != LibraryEntry.READY || entry.sourcePath.isNotEmpty())
    val unavailable = entry != null && !entry.available
    val warning = pending || unavailable || entry?.error?.isNotEmpty() == true
    if (warning) Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (warning) {
            TextButton(onClick = { showDetails = true }, modifier = Modifier.weight(1f)) {
                if (snapshot.busy && entry?.state == LibraryEntry.COPYING) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(if (pending) R.string.library_pending else R.string.library_unavailable),
                    style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    if (showDetails && entry != null) AlertDialog(
        onDismissRequest = { showDetails = false },
        text = { Column {
            if (pending && entry.state != LibraryEntry.READY) Text(stringResource(
                if (isDocumentPath(entry.sourcePath)) R.string.library_waiting_external else R.string.library_waiting,
                entry.folderPath.ifEmpty { rootLabel(entry.rootUri) }))
            if (entry.error.isNotEmpty()) Text(entry.error)
            if (unavailable) Text(stringResource(R.string.library_unavailable))
        } },
        confirmButton = { TextButton(onClick = { vm.refresh(); showDetails = false }) {
            Text(stringResource(if (pending) R.string.library_retry else R.string.library_refresh))
        } },
        dismissButton = { TextButton(onClick = { showDetails = false }) { Text(stringResource(R.string.library_cancel)) } },
    )
}

@Composable
fun LibraryMoveRecordsDialog(recordIds: List<Long>, onDismiss: () -> Unit, onMoved: () -> Unit) {
    val vm: LibraryViewModel = hiltViewModel()
    val snapshot by vm.library.snapshot.collectAsStateWithLifecycle()
    FolderDialog(vm, recordIds.singleOrNull()?.let { snapshot.entries[it]?.folderUri } ?: snapshot.recordingFolder,
        moving = true, onDismiss = onDismiss) {
        vm.move(recordIds, it) { success -> if (success) onMoved() }
        onDismiss()
    }
}

fun LibrarySnapshot.canMoveRecord(recordId: Long): Boolean {
    val entry = entries[recordId]
    val pending = entry != null && (entry.state != LibraryEntry.READY || entry.sourcePath.isNotEmpty())
    return folders.isNotEmpty() && !busy &&
        (!pending || entry?.state == LibraryEntry.WAITING && entry.documentUri.isEmpty())
}

@Composable
private fun FolderDialog(
    vm: LibraryViewModel,
    initialFolder: String?,
    moving: Boolean = false,
    createOnly: Boolean = false,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val snapshot by vm.library.snapshot.collectAsStateWithLifecycle()
    val folders = snapshot.folders
    var selectedUri by remember { mutableStateOf(initialFolder) }
    var creatingIn by remember {
        mutableStateOf(if (createOnly) folders.firstOrNull { it.uri == initialFolder } ?: folders.firstOrNull() else null)
    }
    var name by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    val busy = snapshot.busy || submitting
    val selected = folders.firstOrNull { it.uri == selectedUri } ?: folders.firstOrNull()
    var expanded by remember(folders.map { it.rootUri }.toSet()) {
        val initial = folders.firstOrNull { it.uri == initialFolder }
        val parents = initial?.path?.split('/')?.let { components ->
            (0..components.size).map { initial.rootUri + "|" + components.take(it).joinToString("/") }
        }.orEmpty()
        mutableStateOf(folders.filter { it.depth == 0 }.map { it.rootUri + "|" }.toSet() + parents)
    }
    val visible = folders.sortedWith(compareBy({ it.rootUri }, { it.path })).filter { folder ->
        val components = folder.path.split('/').filter { it.isNotEmpty() }
        (0 until components.size).all { depth -> folder.rootUri + "|" + components.take(depth).joinToString("/") in expanded }
    }
    val closeOrBack = {
        if (!submitting) {
            onDismiss()
        }
    }
    AlertDialog(onDismissRequest = closeOrBack,
        title = { Text(stringResource(if (creatingIn != null) R.string.library_new_folder
            else if (createOnly) R.string.library_choose else R.string.library_tree)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val parent = creatingIn
            if (parent != null) {
                Text(stringResource(R.string.library_folder_parent, folderLabel(parent)))
                TextButton(onClick = { creatingIn = null }, enabled = !busy) {
                    Text(stringResource(R.string.library_choose))
                }
                OutlinedTextField(name, { name = it }, enabled = !busy, singleLine = true,
                    label = { Text(stringResource(R.string.library_folder_name)) })
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                    items(visible, key = { it.uri }) { folder ->
                        Surface(color = if (folder.uri == selected?.uri) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.small) {
                            Row(Modifier.fillMaxWidth().selectable(selected = folder.uri == selected?.uri,
                                enabled = !busy, role = Role.RadioButton, onClick = { selectedUri = folder.uri })
                                .padding(start = (folder.depth.coerceAtMost(8) * 12).dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                val key = folder.rootUri + "|" + folder.path
                                IconButton(onClick = { expanded = if (key in expanded) expanded - key else expanded + key }) {
                                    Icon(if (key in expanded) Icons.Default.ExpandMore else Icons.AutoMirrored.Filled.ArrowRight,
                                        stringResource(R.string.library_expand))
                                }
                                val isRecordingFolder = snapshot.externalMode && folder.uri == snapshot.recordingFolder
                                Icon(if (isRecordingFolder) Icons.Default.FolderSpecial else Icons.Default.Folder,
                                    contentDescription = if (isRecordingFolder) stringResource(R.string.library_recording_folder) else null,
                                    tint = if (isRecordingFolder) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp))
                                Text(if (folder.path.isEmpty()) rootLabel(folder.rootUri) else folder.path.substringAfterLast('/'),
                                    modifier = Modifier.weight(1f).padding(vertical = 12.dp, horizontal = 4.dp))
                            }
                        }
                    }
                }
                if (selected != null) {
                    Text(folderLabel(selected), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        } },
        confirmButton = {
            val parent = creatingIn
            TextButton(enabled = !busy && if (parent != null) SafStorage.validName(name.trim()) else selected != null,
                onClick = {
                    if (parent != null) {
                        submitting = true
                        vm.createFolder(parent.uri, name.trim()) { success ->
                            submitting = false
                            if (success) {
                                onDismiss()
                            }
                        }
                    } else selected?.let {
                        if (createOnly) creatingIn = it else onSelect(it.uri)
                    }
                }) {
                Text(stringResource(if (parent != null) R.string.library_create_folder
                    else if (moving) R.string.library_move_here else R.string.library_choose))
            }
        },
        dismissButton = { TextButton(onClick = closeOrBack, enabled = !submitting) {
            Text(stringResource(R.string.library_cancel))
        } },
    )
}

internal fun rootLabel(root: String): String = Uri.decode(root.toUri().lastPathSegment.orEmpty()).substringAfter(':').ifEmpty { "Recordings" }
private fun folderLabel(folder: LibraryFolder) = listOf(rootLabel(folder.rootUri), folder.path).filter { it.isNotEmpty() }.joinToString(" / ")
