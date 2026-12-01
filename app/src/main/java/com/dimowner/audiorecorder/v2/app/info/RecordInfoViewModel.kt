/*
 * Copyright 2026 Dmytro Ponomarenko
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.dimowner.audiorecorder.v2.app.info

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.core.net.toUri
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dimowner.audiorecorder.v2.audio.readAuthorName
import com.dimowner.audiorecorder.v2.audio.readDescription
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.RecordsDataSource
import com.dimowner.audiorecorder.v2.di.qualifiers.IoDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import javax.inject.Inject

/**
 * ViewModel for the RecordInfoScreen.
 * Loads the record's author name asynchronously from file metadata and allows
 * saving a description that is persisted to the database and written as a COMMENT tag.
 */
@HiltViewModel
class RecordInfoViewModel @Inject constructor(
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val recordsDataSource: RecordsDataSource,
    private val prefs: PrefsV2,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val operations: com.dimowner.audiorecorder.v2.data.RecordOperations = com.dimowner.audiorecorder.v2.data.RecordOperations(recordsDataSource, prefs),
) : ViewModel() {

    private val _recordInfo = mutableStateOf<RecordInfoState?>(null)
    val recordInfo: State<RecordInfoState?> = _recordInfo
    private var loadedId: Long? = null
    private var generation = 0L
    private var descriptionRevision = 0L
    private var loadJob: Job? = null
    private var authorJob: Job? = null
    private var descriptionJob: Job? = null

    fun load(id: Long) {
        if (loadedId == id && (loadJob?.isActive == true || _recordInfo.value != null)) return
        loadedId = id
        val request = ++generation
        descriptionRevision++
        loadJob?.cancel(); authorJob?.cancel(); descriptionJob?.cancel()
        _recordInfo.value = null
        _authorName.value = null
        _description.value = null
        loadJob = viewModelScope.launch {
            try {
                val record = withContext(ioDispatcher) { recordsDataSource.getRecord(id) }
                if (generation != request) return@launch
                _recordInfo.value = record?.toRecordInfoState()
                record?.let { loadAuthorName(it.path); loadDescription(it.id, it.path, it.description) }
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) { Timber.w(failure, "Record info unavailable") }
        }
    }

    /** Last chosen state of the "Also save to audio file" checkbox in the description dialog. */
    val saveDescriptionToFile: Boolean
        get() = prefs.saveDescriptionToFile

    /**
     * Null means the author name is still loading.
     * An empty string means no author tag was found.
     * A non-empty string is the resolved author name.
     */
    private val _authorName = mutableStateOf<String?>(null)
    val authorName: State<String?> = _authorName

    /**
     * Null means the description is still loading.
     * Holds the loaded or saved description.
     */
    private val _description = mutableStateOf<String?>(null)
    val description: State<String?> = _description

    /** True while a save operation is in progress. */
    private val _isSaving = mutableStateOf(false)
    val isSaving: State<Boolean> = _isSaving

    fun loadAuthorName(filePath: String) {
        if (_authorName.value != null) return
        val request = generation
        authorJob?.cancel()
        authorJob = viewModelScope.launch {
            val name = try { withContext(ioDispatcher) {
                if (filePath.startsWith("content://")) {
                    val retriever = android.media.MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, filePath.toUri())
                        retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: ""
                    } catch (cancel: CancellationException) { throw cancel
                    } catch (_: Exception) { "" } finally { retriever.release() }
                } else File(filePath).readAuthorName()
            } } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) { Timber.w(failure, "Record author unavailable"); "" }
            if (request == generation) _authorName.value = name
        }
    }

    /**
     * Loads the description dynamically. It attempts to read it from database first,
     * and as a fallback reads directly from the physical file tags via [readDescription].
     * Synchronizes database if tag is found and DB description is blank.
     */
    fun loadDescription(recordId: Long, filePath: String, fallback: String) {
        if (_description.value != null) return
        val request = generation
        val revision = ++descriptionRevision
        descriptionJob?.cancel()
        descriptionJob = viewModelScope.launch {
            val desc = try { withContext(ioDispatcher) {
                val dbRecord = recordsDataSource.getRecord(recordId)
                if (dbRecord != null && dbRecord.description.isNotBlank()) {
                    dbRecord.description
                } else {
                    val fileDesc = if (filePath.startsWith("content://")) "" else File(filePath).readDescription()
                    if (fileDesc.isNotBlank() && dbRecord != null) {
                        try {
                            recordsDataSource.cacheDescription(recordId, filePath, fileDesc)
                        } catch (cancel: CancellationException) { throw cancel
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to cache file description in DB")
                        }
                        fileDesc
                    } else {
                        dbRecord?.description ?: fallback
                    }
                }
            } } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) { Timber.w(failure, "Record description unavailable"); fallback }
            if (request == generation && revision == descriptionRevision) _description.value = desc
        }
    }

    /**
     * Saves the description to the Room database and, when [writeToFile] is true,
     * also writes it as the COMMENT tag in the audio file metadata.
     *
     * @param recordId  The database id of the record to update.
     * @param description The new description text.
     * @param writeToFile When true, also embed the description in the audio file.
     * @param writeToFileSupported Whether the record's format supports embedding the
     * description (false for 3GP). The checkbox choice is only remembered when supported.
     * @param onDone    Called on the main thread when the save completes (success or failure).
     */
    fun saveDescription(
        recordId: Long,
        description: String,
        writeToFile: Boolean,
        writeToFileSupported: Boolean = true,
        onDone: (success: Boolean) -> Unit = {},
    ) {
        if (_isSaving.value) { onDone(false); return }
        val request = generation
        val revision = ++descriptionRevision
        descriptionJob?.cancel()
        _isSaving.value = true
        if (writeToFileSupported) prefs.saveDescriptionToFile = writeToFile
        viewModelScope.launch {
            var success = false
            try {
                success = withContext(ioDispatcher) {
                    operations.description(recordId, description, writeToFile).isSuccess
                }
                if (success && request == generation && revision == descriptionRevision) {
                    val saved = description.take(com.dimowner.audiorecorder.AppConstantsV2.RECORD_DESCRIPTION_MAX_LENGTH)
                    _description.value = saved
                    _recordInfo.value = _recordInfo.value?.copy(description = saved)
                }
            } catch (cancel: CancellationException) { throw cancel
            } catch (failure: Exception) { Timber.w(failure, "Could not save description")
            } finally { _isSaving.value = false }
            if (request == generation) {
                onDone(success)
                if (!success && _description.value == null) {
                    _recordInfo.value?.let { loadDescription(it.id, it.location, it.description) }
                }
            }
        }
    }
}
