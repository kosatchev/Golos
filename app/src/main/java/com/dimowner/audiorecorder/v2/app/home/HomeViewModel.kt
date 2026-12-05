/*
* Copyright 2024 Dmytro Ponomarenko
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

package com.dimowner.audiorecorder.v2.app.home

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dimowner.audiorecorder.AppConstantsV2
import com.dimowner.audiorecorder.AppConstantsV2.RECORDING_GRID_STEP
import com.dimowner.audiorecorder.v2.audio.PlaybackInterval
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.audio.WaveformDecodeService
import com.dimowner.audiorecorder.v2.audio.AudioExportService
import com.dimowner.audiorecorder.audio.player.AudioPlaybackService
import com.dimowner.audiorecorder.audio.player.PlayerState
import com.dimowner.audiorecorder.v2.audio.PlaybackController
import com.dimowner.audiorecorder.exception.AppException
import com.dimowner.audiorecorder.exception.ErrorParser
import com.dimowner.audiorecorder.util.AndroidUtils
import com.dimowner.audiorecorder.util.AudioManagerHelper
import com.dimowner.audiorecorder.util.BluetoothDeviceInfo
import com.dimowner.audiorecorder.util.BluetoothMicState
import com.dimowner.audiorecorder.util.TimeUtils
import com.dimowner.audiorecorder.v2.app.adjustWaveformHeights
import com.dimowner.audiorecorder.v2.app.calculateGridStep
import com.dimowner.audiorecorder.v2.app.calculateScale
import com.dimowner.audiorecorder.v2.app.components.WaveformState
import com.dimowner.audiorecorder.v2.app.info.RecordInfoState
import com.dimowner.audiorecorder.v2.app.info.toRecordInfoState
import com.dimowner.audiorecorder.v2.app.isDescriptionFileWriteSupported
import com.dimowner.audiorecorder.v2.app.toInfoCombinedText
import com.dimowner.audiorecorder.v2.audio.AudioRecordingService
import com.dimowner.audiorecorder.v2.audio.AudioServiceConnections
import com.dimowner.audiorecorder.v2.audio.AudioRecordingServiceEvent
import com.dimowner.audiorecorder.v2.audio.RecordingServiceState
import com.dimowner.audiorecorder.v2.audio.RecordingState
import com.dimowner.audiorecorder.v2.data.FileDataSource
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.RecordsDataSource
import com.dimowner.audiorecorder.v2.data.RecordOperations
import com.dimowner.audiorecorder.v2.app.errorMessage
import com.dimowner.audiorecorder.v2.library.AudioImportService
import com.dimowner.audiorecorder.v2.library.AudioImportStatus
import com.dimowner.audiorecorder.v2.data.extensions.isLostRecord
import com.dimowner.audiorecorder.v2.data.model.AudioSource
import com.dimowner.audiorecorder.v2.data.model.PlaybackSpeed
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.analytics.AnalyticsTracker
import com.dimowner.audiorecorder.v2.data.model.isSystemAudioCaptureSupported
import com.dimowner.audiorecorder.v2.di.qualifiers.IoDispatcher
import com.dimowner.audiorecorder.v2.di.qualifiers.MainDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import javax.inject.Inject

private const val RECORDING_PROGRESS_UPDATE_INTERVAL = 1000L //mills.

@SuppressWarnings("LongParameterList")
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val recordsDataSource: RecordsDataSource,
    private val fileDataSource: FileDataSource,
    private val prefs: PrefsV2,
    private val audioPlayer: PlaybackController,
    private val audioManagerHelper: AudioManagerHelper,
    private val analyticsTracker: AnalyticsTracker,
    @param:MainDispatcher private val mainDispatcher: CoroutineDispatcher,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationContext context: Context,
    private val operations: RecordOperations = RecordOperations(recordsDataSource, prefs),
    private val importStatus: AudioImportStatus = AudioImportStatus(),
    private val recordingOwnership: com.dimowner.audiorecorder.v2.audio.RecordingOwnership = com.dimowner.audiorecorder.v2.audio.RecordingOwnership(),
) : AndroidViewModel(context as Application), HomePresentation {

    @Inject lateinit var sharing: com.dimowner.audiorecorder.v2.data.export.RecordSharing
    @Inject lateinit var transcription: com.dimowner.audiorecorder.v2.transcription.TranscriptionRepository

    private data class WaveformRequest(val id: Long, val path: String, val duration: Long, val size: Long, val created: Long)
    private val externalWaveforms = java.util.concurrent.ConcurrentHashMap.newKeySet<WaveformRequest>()
    private val loadGeneration = java.util.concurrent.atomic.AtomicLong()
    private var recordingUiActive = false
    private var recordingUiId: Long? = null
    private var recordingInfoGeneration = 0L
    private var recordingInfoJob: Job? = null
    private var descriptionDialogRevision = 0L
    private var descriptionSaveJob: Job? = null
    private var discardedRecordingId: Long? = null
    private var recordingStateJob: Job? = null
    private var recordingEventJob: Job? = null

    // Guards the "always use Bluetooth mic" auto-enable so it runs once per availability period
    private var bluetoothAutoEnableRequested = false

    private val _state = mutableStateOf(HomeScreenState(skipSilence = audioPlayer.getSkipSilenceEnabled()))
    override val state: State<HomeScreenState> = _state


    private val _event = MutableSharedFlow<HomeScreenEvent?>()
    override val event: SharedFlow<HomeScreenEvent?> = _event

    private var cleared = false
    private val services: AudioServiceConnections = AudioServiceConnections(context.applicationContext,
        onRecordingConnected = { service ->
            subscribeRecordingServiceState(service)
            subscribeRecordingServiceEvents(service)
            if (!service.recordingState.value.isRecording()) {
                viewModelScope.launch(ioDispatcher) { checkForBrokenRecords() }
            }
        },
        onRecordingDisconnected = { onRecordingServiceDisconnect() },
        onDecodeProcessing = { processing ->
            if (!cleared) _state.value = _state.value.copy(isShowRecordProcessing = processing)
        },
        onDecoded = { recordId, _ ->
            viewModelScope.launch(ioDispatcher) {
                if (recordId >= 0 && prefs.activeRecordId == recordId)
                    updateState(resetPlayProgress = false, requestWaveform = false)
            }
        })
    private val playbackService get() = services.playback
    private val recordingService get() = services.recording

    init {
        services.bindAudio()
        subscribePlayerUpdates()
        subscribeImportUpdates()
        viewModelScope.launch(mainDispatcher) {
            audioPlayer.queue.collect { queue -> _state.value = _state.value.copy(queueCounter = queue.counter) }
        }
        viewModelScope.launch {
            recordingOwnership.active.drop(1).collect { active ->
                loadGeneration.incrementAndGet()
                if (!active) updateState(resetPlayProgress = false, requestWaveform = false)
            }
        }

        // Register AudioManagerHelper and subscribe to Bluetooth mic state
        _state.value = _state.value.copy(alwaysUseBluetoothMic = prefs.alwaysUseBluetoothMic)
        audioManagerHelper.register()
        viewModelScope.launch {
            audioManagerHelper.bluetoothMicState.collect { bluetoothState ->
                _state.value = _state.value.copy(
                    isBluetoothMicAvailable = bluetoothState.isAvailable,
                    isBluetoothMicEnabled = bluetoothState.isEnabled,
                    bluetoothDeviceName = bluetoothState.deviceName,
                    connectedBluetoothDevices = bluetoothState.connectedDevices,
                    selectedBluetoothDevice = bluetoothState.selectedDevice
                )
                autoEnableBluetoothMicIfNeeded(bluetoothState)
            }
        }
    }

    /**
     * Enables Bluetooth mic routing automatically when the "always use" preference is on
     * and a device becomes available. Attempted once per availability period, so a user
     * turning the switch off manually is not fought until devices disconnect and reconnect.
     */
    private fun autoEnableBluetoothMicIfNeeded(bluetoothState: BluetoothMicState) {
        if (bluetoothState.isAvailable) {
            if (prefs.alwaysUseBluetoothMic && !bluetoothState.isEnabled && !bluetoothAutoEnableRequested) {
                bluetoothAutoEnableRequested = true
                Timber.d("Auto-enabling Bluetooth mic (always use when available)")
                viewModelScope.launch {
                    audioManagerHelper.enableBluetoothMic(true)
                }
            }
        } else {
            bluetoothAutoEnableRequested = false
        }
    }

    private fun onRecordingServiceDisconnect() {
        loadGeneration.incrementAndGet()
        recordingInfoGeneration++
        recordingInfoJob?.cancel()
        recordingStateJob?.cancel()
        recordingStateJob = null
        recordingEventJob?.cancel()
        recordingEventJob = null
    }

    private fun subscribeRecordingServiceState(service: AudioRecordingService) {
        recordingStateJob?.cancel()
        recordingStateJob = viewModelScope.launch {
            val context: Context = getApplication<Application>().applicationContext
            var lastProgressUpdate = 0L
            var initializedRecordId: Long? = null
            var refreshAfterRecording = recordingUiActive
            service.recordingState.collect { recState ->
                val active = recState.isRecording() || recState.recordingState == RecordingState.STARTING ||
                    recState.recordingState == RecordingState.FINALIZING
                val id = recState.recordId.takeIf { recState.isRecording() && it >= 0 }
                if (active != recordingUiActive || id != recordingUiId) {
                    loadGeneration.incrementAndGet()
                    recordingInfoGeneration++
                    recordingInfoJob?.cancel()
                    recordingUiActive = active
                    recordingUiId = id
                    lastProgressUpdate = 0L
                    if (active) _state.value = _state.value.copy(recordInfo = "", recordDescription = "")
                }
                if (active && _state.value.isShowLoadingProgress) _state.value = _state.value.copy(isShowLoadingProgress = false)
                if (active) refreshAfterRecording = true
                if (recState.recordingState == RecordingState.STARTING || recState.recordingState == RecordingState.FINALIZING) {
                    _state.value = _state.value.copy(bottomBarState = BottomBarState.FINALIZING,
                        keepScreenOn = false, waveformState = _state.value.waveformState.copy(isRecording = false))
                } else if (recState.isPaused()) {
                    // Restore live waveform data from the service so the UI reflects the
                    // actual recording position when re-binding after a paused recording.
                    val pausedWaveformState = if (recState.durationMills > 0) {
                        _state.value.waveformState.copy(
                            waveformData = recState.amplitudes,
                            durationSample = recState.totalSampleCount,
                            durationMills = recState.durationMills,
                            progressMills = recState.durationMills,
                            widthScale = recState.widthScale,
                            gridStepMills = RECORDING_GRID_STEP,
                            isRecording = true,
                            waveformDataOffset = recState.waveformDataOffset,
                        )
                    } else {
                        _state.value.waveformState.copy(isRecording = true)
                    }
                    _state.value = state.value.copy(
                        bottomBarState = BottomBarState.PAUSED,
                        recordName = context.getString(R.string.recording_paused),
                        keepScreenOn = false,
                        time = if (recState.durationMills > 0)
                            TimeUtils.formatTimeIntervalHourMinSec2(recState.durationMills)
                        else _state.value.time,
                        isShowWaveform = recState.durationMills > 0 || _state.value.isShowWaveform,
                        waveformState = pausedWaveformState,
                    )
                } else if (recState.isRecording()) {
                    // STARTED may be conflated into PROGRESS after STARTING (shown as
                    // FINALIZING), or when attaching to an already running service. Each
                    // record/part initializes once, independently of transient event states.
                    val prevBottomBarState = _state.value.bottomBarState
                    val isStarted = initializedRecordId != recState.recordId
                    val isResumed = recState.recordingState == RecordingState.RESUMED
                            || (recState.recordingState == RecordingState.PROGRESS
                            && prevBottomBarState == BottomBarState.PAUSED)
                    when {
                        isStarted -> {
                            initializedRecordId = recState.recordId
                            // Recording just started – initialise UI
                            lastProgressUpdate = 0L
                            _state.value = state.value.copy(
                                bottomBarState = BottomBarState.RECORDING,
                                waveformState = WaveformState(isRecording = true),
                                isShowWaveform = true,
                                startTime = "",
                                endTime = "",
                                recordName = context.getString(R.string.recording_progress),
                                recordDescription = "",
                                keepScreenOn = prefs.isKeepScreenOn,
                            )
                        }
                        isResumed -> {
                            // Recording resumed from pause – update BottomBar state without resetting waveform
                            _state.value = _state.value.copy(
                                bottomBarState = BottomBarState.RECORDING,
                                recordName = context.getString(R.string.recording_progress),
                                keepScreenOn = prefs.isKeepScreenOn,
                            )
                        }
                        else -> {
                            _state.value = state.value.copy(
                                bottomBarState = BottomBarState.RECORDING,
                            )
                        }
                    }

                    // Update waveform on every progress tick
                    if (recState.durationMills > 0) {
                        _state.value = _state.value.copy(
                            isShowWaveform = true,
                            showPause = false,
                            showStop = false,
                            time = TimeUtils.formatTimeIntervalHourMinSec2(recState.durationMills),
                            waveformState = _state.value.waveformState.copy(
                                waveformData = recState.amplitudes,
                                durationSample = recState.totalSampleCount,
                                durationMills = recState.durationMills,
                                progressMills = recState.durationMills,
                                widthScale = recState.widthScale,
                                gridStepMills = RECORDING_GRID_STEP,
                                isRecording = true,
                                waveformDataOffset = recState.waveformDataOffset,
                            )
                        )
                    }

                } else {
                    initializedRecordId = null
                    // Covers STOPPED and IDLE (e.g. after stopForegroundService resets state,
                    // or when STOPPED is skipped because the recorded record couldn't be loaded).
                    // Always reconcile the UI to READY_TO_START_RECORDING so a late PROGRESS
                    // event can't leave the BottomBar stuck in RECORDING.
                    if (_state.value.bottomBarState != BottomBarState.READY_TO_START_RECORDING) {
                        _state.value = _state.value.copy(
                            waveformState = _state.value.waveformState.copy(
                                isRecording = false,
                                waveformDataOffset = 0,
                            ),
                            bottomBarState = BottomBarState.READY_TO_START_RECORDING,
                            keepScreenOn = false,
                        )
                    }
                }
                // Metadata I/O must never stall pause/stop/progress delivery from StateFlow.
                val now = System.currentTimeMillis()
                if (id != null && now - lastProgressUpdate >= RECORDING_PROGRESS_UPDATE_INTERVAL) {
                    lastProgressUpdate = now
                    refreshRecordingInfo(id)
                }
                if (recState.recordingState == RecordingState.IDLE && refreshAfterRecording) {
                    refreshAfterRecording = false
                    viewModelScope.launch { updateState(resetPlayProgress = false) }
                }
            }
        }
    }

    private fun subscribeRecordingServiceEvents(service: AudioRecordingService) {
        recordingEventJob?.cancel()
        recordingEventJob = viewModelScope.launch {
            service.event.collect { event ->
                when (event) {
                    is AudioRecordingServiceEvent.RecordingStopped -> {
                        // Primary trigger for post-recording UI update. Using the SharedFlow
                        // event instead of the StateFlow state ensures delivery even when the
                        // rapid STOPPED→IDLE StateFlow transition is conflated and the collector
                        // misses the STOPPED state.
                        handleRecordingStopped(event.recordId, event.recordName)
                    }
                    is AudioRecordingServiceEvent.NewRecordingPartStarted -> {
                        handleNewRecordingPartStarted(event.recordId)
                    }
                    is AudioRecordingServiceEvent.ShowInfoSnack -> {
                        if (!_state.value.isDeleteRecordingProgressRequested) {
                            showInfoMessage(event.message)
                        }
                    }
                    is AudioRecordingServiceEvent.ShowErrorSnack -> {
                        handleError(event.message)
                    }
                    else -> {
                        Timber.d("Unknown Audio Recording Service Event")
                    }
                }
            }
        }
    }

    override fun onPlaybackAction(action: com.dimowner.audiorecorder.v2.app.components.PlaybackAction) = dispatchPlaybackAction(action)

    private fun subscribePlayerUpdates() {
        viewModelScope.launch {
            var previous = audioPlayer.snapshot.value
            var firstDelivery = true
            audioPlayer.snapshot.collect { player ->
                if (player.path.isNotEmpty() && player.path != _state.value.recordPath &&
                    audioPlayer.queue.value.current?.path == player.path && !recordingOwnsUi()) {
                    updateState(resetPlayProgress = false)
                }
                if (firstDelivery || player.skipSilence != previous.skipSilence)
                    _state.value = _state.value.copy(skipSilence = player.skipSilence)
                if (firstDelivery || player.status != previous.status || player.path != previous.path) {
                    _state.value = _state.value.copy(
                        showPause = player.status == PlayerState.PLAYING,
                        showStop = player.status != PlayerState.STOPPED)
                }
                if (!_state.value.isSeek && (firstDelivery || player.position != previous.position) &&
                    player.status != PlayerState.STOPPED) {
                    _state.value = _state.value.copy(
                        waveformState = _state.value.waveformState.copy(progressMills = player.position),
                        progress = millsToProgress(player.position, _state.value.waveformState.durationMills),
                        time = TimeUtils.formatTimeIntervalHourMinSec2(player.position))
                }
                if (player.status == PlayerState.STOPPED && previous.status != PlayerState.STOPPED) moveToStart()
                if (player.error != null && player.error !== previous.error) {
                    Timber.e(player.error)
                    handleError(player.error)
                }
                previous = player
                firstDelivery = false
            }
        }
    }

    internal suspend fun handleRecordingStopped(recordedRecordId: Long, recordName: String?) {
        withContext(ioDispatcher) {
            if (recordedRecordId >= 0) {
                if (discardedRecordingId == recordedRecordId) {
                    discardedRecordingId = null
                    moveRecordToRecycle(recordedRecordId, false)
                } else if (prefs.askToRenameAfterRecordingStopped) {
                    updateState()
                    val record = recordsDataSource.getRecord(recordedRecordId)
                    withContext(mainDispatcher) {
                        val live = recordingService?.recordingState?.value
                        if (prefs.activeRecordId != recordedRecordId ||
                            prefs.recordedRecordId.let { it >= 0 && it != recordedRecordId } ||
                            live?.let { (it.isRecording() || it.recordingState == RecordingState.STARTING ||
                                it.recordingState == RecordingState.FINALIZING) && it.recordId != recordedRecordId } == true)
                            return@withContext
                        _state.value = _state.value.copy(
                            recordId = record?.id ?: recordedRecordId,
                            renameAfterRecordingId = recordedRecordId,
                            isBookmarked = record?.isBookmarked ?: false,
                            recordName = recordName ?: _state.value.recordName,
                            recordDescription = record?.description ?: "",
                            recordFormat = record?.format ?: "",
                            recordPath = record?.path ?: "",
                            showRenameAfterRecordingDialog = true,
                            keepScreenOn = false,
                        )
                    }
                } else {
                    updateState()
                    // No rename prompt – surface the one-time local storage info now.
                    maybeShowLocalStorageInfoDialog()
                }
            }
        }
    }

    private fun handleNewRecordingPartStarted(recordId: Long) {
        viewModelScope.launch(ioDispatcher) {
            recordsDataSource.getRecord(recordId)?.let {
                showInfoMessage(R.string.new_recording_part_started)
            }
        }
    }

    private fun handleError(exception: AppException) {
        val context: Context = getApplication<Application>().applicationContext
        emitEvent(
            HomeScreenEvent.ShowErrorSnack(
                context.getString(ErrorParser.parseException(exception))
            )
        )
    }

    private fun handleError(text: String) {
        emitEvent(
            HomeScreenEvent.ShowErrorSnack(text)
        )
    }

    private fun showInfoMessage(text: String) {
        emitEvent(
            HomeScreenEvent.ShowInfoSnack(
                text
            )
        )
    }

    private fun showInfoMessage(@StringRes resId: Int) {
        val context: Context = getApplication<Application>().applicationContext
        emitEvent(
            HomeScreenEvent.ShowInfoSnack(
                context.getString(resId)
            )
        )
    }

    private fun showInfoMessage(@StringRes resId: Int, vararg formatArgs: Any) {
        val context: Context = getApplication<Application>().applicationContext
        emitEvent(
            HomeScreenEvent.ShowInfoSnack(
                context.getString(resId, *formatArgs)
            )
        )
    }

    fun onStart() {
        // A new foreground visit may retry refused, cancelled or failed decode work.
        externalWaveforms.clear()
        // Re-subscribe to recording service flows if the service is already bound
        // but the jobs were cancelled (e.g. after navigating away and back).
        recordingService?.let { service ->
            if (recordingStateJob == null) {
                subscribeRecordingServiceState(service)
            }
            if (recordingEventJob == null) {
                subscribeRecordingServiceEvents(service)
            }
        }

        val audioSource = prefs.settingAudioSource
        _state.value = _state.value.copy(
            selectedAudioSource = audioSource,
            isSystemAudioRecordingSelected = audioSource.isSystemAudio && isSystemAudioCaptureSupported(),
        )

        showLoadingProgress(true)
        viewModelScope.launch(ioDispatcher) {
            updateState(false)
            // Check for broken records after a potentially interrupted recording
            if (recordingService?.recordingState?.value?.isRecording() == false) {
                checkForBrokenRecords()
            }
            //Update playback progress if playback service is running and paused.
            playbackService?.let { service ->
                withContext(mainDispatcher) {
                    if (service.isPaused()) {
                        val currentPosition = service.getCurrentProgress()
                        handleSeekProgress(currentPosition)
                        _state.value = _state.value.copy(
                            showPause = false,
                            showStop = true
                        )
                    }
                }
            }
        }

        services.bindDecoder()
    }

    private fun onStop() {
        loadGeneration.incrementAndGet()
        recordingInfoGeneration++
        recordingInfoJob?.cancel()
        recordingStateJob?.cancel()
        recordingStateJob = null
        recordingEventJob?.cancel()
        recordingEventJob = null
    }

    private fun refreshRecordingInfo(id: Long) {
        if (recordingInfoJob?.isActive == true) return
        val generation = recordingInfoGeneration
        recordingInfoJob = viewModelScope.launch(mainDispatcher) {
            try {
                val info = withContext(ioDispatcher) {
                    recordsDataSource.getRecord(id)?.let { record ->
                        val size = if (record.path.startsWith("content://")) record.size else File(record.path).length()
                        record.copy(size = size).toInfoCombinedText(getApplication())
                    }
                }
                if (generation == recordingInfoGeneration && recordingUiId == id && recordingUiActive && info != null)
                    _state.value = _state.value.copy(recordInfo = info)
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (failure: Exception) { Timber.w(failure, "Recording metadata unavailable") }
        }
    }

    private fun recordingOwnsUi(): Boolean = recordingOwnership.active.value || recordingUiActive || prefs.recordedRecordId >= 0 ||
        recordingService?.recordingState?.value?.let {
            it.isRecording() || it.recordingState == RecordingState.STARTING || it.recordingState == RecordingState.FINALIZING
        } == true

    /** Publish only the newest query for the same selection while the recorder does not own UI. */
    private suspend fun updateState(resetPlayProgress: Boolean = true, requestWaveform: Boolean = true): Unit = withContext(mainDispatcher) {
        val request = loadGeneration.incrementAndGet()
        if (recordingOwnsUi()) {
            _state.value = _state.value.copy(isShowLoadingProgress = false)
            return@withContext
        }
        val selectedId = prefs.activeRecordId
        fun current() = request == loadGeneration.get() && selectedId == prefs.activeRecordId && !recordingOwnsUi()
        try {
            val (activeRecord, lostRecord) = withContext(ioDispatcher) {
                val row = recordsDataSource.getActiveRecord()
                row to row?.takeIf { it.isLostRecord() }
            }
            if (!current()) return@withContext
            if (activeRecord != null) {
                if (activeRecord.id != selectedId) return@withContext
                val context = getApplication<Application>()
                if (requestWaveform && (activeRecord.path.startsWith("content://") || File(activeRecord.path).parentFile ==
                        File(context.filesDir, com.dimowner.audiorecorder.v2.library.LibraryRepository.IMPORT_DIRECTORY)) &&
                    !activeRecord.isWaveformProcessed && activeRecord.amps.isEmpty() && activeRecord.durationMills > 0 &&
                    activeRecord.durationMills < com.dimowner.audiorecorder.AppConstants.DECODE_DURATION && !services.isDecoding(activeRecord.id)) {
                    val source = WaveformRequest(activeRecord.id, activeRecord.path, activeRecord.durationMills, activeRecord.size, activeRecord.created)
                    if (externalWaveforms.add(source) && !decodeRecord(activeRecord.id, activeRecord.path, activeRecord.durationMills))
                        externalWaveforms.remove(source)
                }
                val oldPath = _state.value.recordPath
                val previousRange = _state.value.playbackInterval?.let { range ->
                    if (!resetPlayProgress && _state.value.recordId == activeRecord.id &&
                        range.duration == activeRecord.durationMills && range.path == oldPath)
                        range.copy(path = activeRecord.path) else range
                }
                val bounds = if (activeRecord.durationMills > 0) previousRange?.takeIf {
                    it.path == activeRecord.path && it.duration == activeRecord.durationMills
                } ?: audioPlayer.getPlaybackInterval()?.takeIf {
                    it.path == activeRecord.path && it.duration == activeRecord.durationMills
                } ?: PlaybackInterval(activeRecord.path, activeRecord.durationMills) else null
                val sameSource = previousRange?.path == bounds?.path && previousRange?.duration == bounds?.duration
                val position = if (resetPlayProgress || !sameSource) bounds?.start ?: 0L else
                    _state.value.waveformState.progressMills.coerceIn(0, activeRecord.durationMills.coerceAtLeast(0))
                _state.value = _state.value.copy(
                    time = TimeUtils.formatTimeIntervalHourMinSec2(position),
                    progress = millsToProgress(position, activeRecord.durationMills), playbackInterval = bounds,
                    playbackZoom = if (sameSource) _state.value.playbackZoom else 0f,
                    waveformState = _state.value.waveformState.copy(
                        widthScale = calculateScale(activeRecord.durationMills, defaultWidthScale = AppConstantsV2.DEFAULT_WIDTH_SCALE),
                        durationMills = activeRecord.durationMills, progressMills = position,
                        waveformData = adjustWaveformHeights(activeRecord.amps), durationSample = activeRecord.amps.size,
                        gridStepMills = calculateGridStep(activeRecord.durationMills), isRecording = false, waveformDataOffset = 0),
                    startTime = TimeUtils.formatTimeIntervalHourMinSec2(0),
                    endTime = TimeUtils.formatTimeIntervalHourMinSec2(activeRecord.durationMills),
                    recordId = activeRecord.id, isBookmarked = activeRecord.isBookmarked, recordFormat = activeRecord.format,
                    recordPath = activeRecord.path, recordName = activeRecord.name, recordDescription = activeRecord.description,
                    recordInfo = activeRecord.toInfoCombinedText(context), isShowWaveform = true, isShowLoadingProgress = false,
                    isDeleteRecordingProgressRequested = false, showLostRecordsDialog = lostRecord != null, lostRecord = lostRecord)
                if (!resetPlayProgress && oldPath != activeRecord.path && previousRange?.path == activeRecord.path)
                    audioPlayer.relocateSource(oldPath, activeRecord.path, activeRecord.name)
                audioPlayer.setPlaybackInterval(bounds)
            } else {
                val bluetooth = audioManagerHelper.bluetoothMicState.value
                _state.value = HomeScreenState(
                    skipSilence = audioPlayer.getSkipSilenceEnabled(),
                    isBluetoothMicAvailable = bluetooth.isAvailable, isBluetoothMicEnabled = bluetooth.isEnabled,
                    bluetoothDeviceName = bluetooth.deviceName, connectedBluetoothDevices = bluetooth.connectedDevices,
                    selectedBluetoothDevice = bluetooth.selectedDevice, alwaysUseBluetoothMic = prefs.alwaysUseBluetoothMic,
                    isShowImportProgress = importStatus.state.value.pending > 0,
                    selectedAudioSource = prefs.settingAudioSource,
                    isSystemAudioRecordingSelected = prefs.settingAudioSource.isSystemAudio && isSystemAudioCaptureSupported())
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
        } catch (failure: Exception) {
            if (current()) { _state.value = _state.value.copy(isShowLoadingProgress = false); Timber.w(failure, "Active record unavailable") }
        } finally {
            if (request == loadGeneration.get()) _state.value = _state.value.copy(isShowLoadingProgress = false)
        }
    }

    private fun subscribeImportUpdates() {
        viewModelScope.launch {
            var revision = importStatus.state.value.openRevision
            importStatus.state.collect { progress ->
                _state.value = _state.value.copy(isShowImportProgress = progress.pending > 0)
                if (progress.openRevision != revision) {
                    revision = progress.openRevision
                    if (progress.openedRecordId == prefs.activeRecordId) withContext(ioDispatcher) { updateState() }
                }
            }
        }
    }

    fun importAudioFile(uri: Uri) {
        try {
            AudioImportService.request(getApplication<Application>(), arrayListOf(uri), openAfter = true)
        } catch (error: RuntimeException) {
            Timber.w(error)
            handleError(getApplication<Application>().getString(R.string.import_failed))
        }
    }

    private fun decodeRecord(recordId: Long, path: String, durationMills: Long): Boolean =
        WaveformDecodeService.request(
            getApplication<Application>().applicationContext,
            recordId,
            path,
            durationMills
        )

    @Inject lateinit var fragmentLibrary: com.dimowner.audiorecorder.v2.library.LibraryRepository
    @Inject lateinit var fragments: com.dimowner.audiorecorder.v2.data.export.FragmentSharing
    private fun shareSelection(textOnly: Boolean) {
        val snapshot = _state.value
        val bounds = snapshot.playbackInterval?.takeIf { it.hasMarkers } ?: return
        viewModelScope.launch(mainDispatcher) {
            try {
                val prepared = withContext(ioDispatcher) { fragmentLibrary.prepareEditorSource(snapshot.recordId) }
                val (record, hash) = requireNotNull(prepared)
                require(record.path == snapshot.recordPath && record.duration == bounds.duration)
                fragments.request(com.dimowner.audiorecorder.v2.data.export.FragmentShareRequest(
                    com.dimowner.audiorecorder.v2.editing.AudioEditSource(record.id, hash, record.added, record.duration),
                    bounds.start, bounds.end, textOnly = textOnly))
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (failure: Exception) { Timber.w(failure); showInfoMessage(R.string.fragment_share_failed) }
        }
    }

    fun shareActiveRecord() {
        val id = _state.value.recordId
        viewModelScope.launch(ioDispatcher) {
            val result = sharing.share(listOf(id))
            if (!result.isSuccess) handleError(result.errorMessage(getApplication()))
        }
    }

    fun showActiveRecordInfo() {
        val id = _state.value.recordId
        viewModelScope.launch(ioDispatcher) {
            recordsDataSource.getRecord(id)?.toRecordInfoState()?.let {
                emitEvent(HomeScreenEvent.RecordInformationEvent(it))
            }
        }
    }

    fun renameRecord(recordId: Long, newName: String) {
        if (recordId < 0) return
        showLoadingProgress(true)
        viewModelScope.launch(mainDispatcher) {
            try {
                val record = withContext(ioDispatcher) { recordsDataSource.getRecord(recordId) }
                if (record == null) handleError(getApplication<Application>().getString(R.string.library_error))
                else if (withContext(ioDispatcher) { performRenameActiveRecord(newName, record) }) updateState(false)
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (failure: Exception) {
                Timber.w(failure, "Could not rename recording")
                handleError(getApplication<Application>().getString(R.string.library_error))
            } finally { showLoadingProgress(false) }
        }
    }

    private suspend fun performRenameActiveRecord(newName: String, activeRecord: Record): Boolean {
        val result = operations.rename(activeRecord.id, newName)
        if (!result.isSuccess) {
            handleError(result.errorMessage(getApplication<Application>()))
            showLoadingProgress(false)
            return false
        }
        if (activeRecord.name != newName) showInfoMessage(R.string.msg_record_renamed, newName)
        return true
    }

    private fun updateActiveRecordNameAndDescription(
        newName: String,
        newDescription: String,
        writeToFile: Boolean,
        transcribe: Boolean = false,
    ) {
        if (_state.value.isSavingRecording) return
        val pendingId = _state.value.renameAfterRecordingId
        _state.value = _state.value.copy(isSavingRecording = true)
        showLoadingProgress(true)
        viewModelScope.launch(ioDispatcher) {
            try {
                val activeRecord = if (pendingId >= 0) recordsDataSource.getRecord(pendingId) else recordsDataSource.getActiveRecord()
                if (activeRecord != null) {
                    if (!performRenameActiveRecord(newName, activeRecord)) return@launch
                    if (!operations.description(activeRecord.id, newDescription, writeToFile).isSuccess) {
                        showLoadingProgress(false)
                        handleError(getApplication<Application>().getString(R.string.library_error))
                        return@launch
                    }
                    withContext(mainDispatcher) { _state.value = _state.value.copy(showRenameAfterRecordingDialog = false, renameAfterRecordingId = -1) }
                    updateState(false)
                    if (transcribe) {
                        try {
                            transcription.enqueue(activeRecord.id)
                            val context = getApplication<Application>()
                            if (!com.dimowner.audiorecorder.v2.transcription.TranscriptionService.request(context)) transcription.startFailed()
                            else transcription.watchServiceStart()
                        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
                        } catch (error: Exception) {
                            Timber.e(error)
                            handleError(getApplication<Application>().getString(R.string.transcription_start_failed))
                        }
                    }
                } else handleError(getApplication<Application>().getString(R.string.library_error))
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (failure: Exception) {
                Timber.w(failure, "Cannot finish saving the new recording")
                handleError(getApplication<Application>().getString(R.string.library_error))
            } finally { withContext(mainDispatcher) {
                _state.value = _state.value.copy(isSavingRecording = false, isShowLoadingProgress = false)
            } }
        }
    }

    fun showDescriptionDialog() {
        if (_state.value.recordId < 0 || descriptionSaveJob?.isActive == true) return
        descriptionDialogRevision++
        _state.value = _state.value.copy(
            showDescriptionDialog = true,
            descriptionRecordId = _state.value.recordId,
            descriptionInitialText = _state.value.recordDescription,
            descriptionRecordFormat = _state.value.recordFormat,
            descriptionRecordPath = _state.value.recordPath,
            saveDescriptionToFile = prefs.saveDescriptionToFile,
        )
    }

    fun dismissDescriptionDialog() {
        descriptionDialogRevision++
        _state.value = _state.value.copy(showDescriptionDialog = false, descriptionRecordId = -1)
    }

    fun saveActiveRecordDescription(description: String, writeToFile: Boolean) {
        val target = _state.value.descriptionRecordId
        if (target < 0 || descriptionSaveJob?.isActive == true) return
        val revision = descriptionDialogRevision
        _state.value = _state.value.copy(isSavingDescription = true)
        val isFileWriteSupported = isDescriptionFileWriteSupported(_state.value.descriptionRecordFormat, _state.value.descriptionRecordPath)
        if (isFileWriteSupported) {
            prefs.saveDescriptionToFile = writeToFile
        }

        descriptionSaveJob = viewModelScope.launch(mainDispatcher) {
            try {
                val result = withContext(ioDispatcher) { operations.description(target, description, writeToFile) }
                if (!result.isSuccess) { handleError(result.errorMessage(getApplication())); return@launch }
                val sameRecord = _state.value.recordId == target && prefs.activeRecordId == target
                val sameDialog = revision == descriptionDialogRevision
                _state.value = _state.value.copy(
                    showDescriptionDialog = if (sameDialog) false else _state.value.showDescriptionDialog,
                    descriptionRecordId = if (sameDialog) -1 else _state.value.descriptionRecordId,
                    recordDescription = if (sameRecord) description.take(AppConstantsV2.RECORD_DESCRIPTION_MAX_LENGTH) else _state.value.recordDescription)
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
            } catch (failure: Exception) { Timber.w(failure, "Could not save record description"); handleError(getApplication<Application>().getString(R.string.library_error))
            } finally { _state.value = _state.value.copy(isSavingDescription = false) }
        }
    }

    fun openActiveRecordWithAnotherApp() {
        val id = _state.value.recordId
        viewModelScope.launch(ioDispatcher) {
            val result = sharing.open(id)
            if (!result.isSuccess) handleError(result.errorMessage(getApplication()))
        }
    }

    fun saveRecordAs(recordId: Long) {
        if (recordId < 0) return
        try {
            AudioExportService.request(getApplication<Application>(), recordId)
        } catch (failure: RuntimeException) {
            Timber.w(failure, "Could not start record export")
            handleError(getApplication<Application>().getString(R.string.library_error))
        }
    }

    fun deleteRecord(recordId: Long) {
        if (recordId >= 0) moveRecordToRecycle(recordId)
    }

    private fun moveRecordToRecycle(recordId: Long, showName: Boolean = true) {
        showLoadingProgress(true)
        viewModelScope.launch(mainDispatcher) {
            var confirmed = false
            try {
                val record = withContext(ioDispatcher) { recordsDataSource.getRecord(recordId) }
                if (record != null && withContext(ioDispatcher) {
                    operations.recycle(recordId).also { confirmed = it.isSuccess }
                }.isSuccess) {
                    applyRecycledRecord(recordId)
                    withContext(ioDispatcher) { updateState(resetPlayProgress = false) }
                    emitEvent(HomeScreenEvent.RecordMovedToRecycleSnack(recordId, if (showName) record.name else null))
                } else {
                    handleError(getApplication<Application>().getString(R.string.msg_move_to_trash_failed))
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                if (confirmed) applyRecycledRecord(recordId)
                throw cancel
            } catch (failure: Exception) {
                Timber.w(failure, "Could not recycle recording")
                handleError(getApplication<Application>().getString(R.string.msg_move_to_trash_failed))
            } finally { showLoadingProgress(false) }
        }
    }

    /** Recheck the target on main after IO; a newer player must keep its ownership. */
    private fun applyRecycledRecord(recordId: Long) {
        if (prefs.activeRecordId != recordId) return
        audioPlayer.stop() // Includes paused and preparing playback.
        prefs.activeRecordId = -1
    }

    fun handleSeekStart() {
        _state.value = _state.value.copy(
            isSeek = true
        )
    }

    fun handleSeekProgress(mills: Long) {
        _state.value = _state.value.copy(
            time = TimeUtils.formatTimeIntervalHourMinSec2(mills),
            progress = millsToProgress(mills, _state.value.waveformState.durationMills),
            waveformState = _state.value.waveformState.copy(
                progressMills = mills
            )
        )
    }

    fun handleSeekEnd(value: Long) {
        val mills = if (audioPlayer.isPlaying()) _state.value.playbackInterval?.seekPosition(value) ?: value else value
        _state.value = _state.value.copy(
            time = TimeUtils.formatTimeIntervalHourMinSec2(mills),
            progress = millsToProgress(mills, _state.value.waveformState.durationMills),
            isSeek = false,
            waveformState = _state.value.waveformState.copy(
                progressMills = mills,
            )
        )
        if (!audioPlayer.isPlaying()) {
            _state.value = _state.value.copy(
                showPause = false,
                showStop = true
            )
        }
        seekPlayerForPreview(mills)
    }

    fun handleProgressBarStateChange(value: Float) {
        val mills = (_state.value.waveformState.durationMills * value).toLong()
        seekToTime(mills)
    }

    private fun seekToTime(value: Long) {
        if (_state.value.isRecording()) return
        val mills = value.coerceIn(0L, _state.value.waveformState.durationMills.coerceAtLeast(0))
        _state.value = _state.value.copy(
            time = TimeUtils.formatTimeIntervalHourMinSec2(mills),
            progress = millsToProgress(mills, _state.value.waveformState.durationMills),
            waveformState = _state.value.waveformState.copy(
                progressMills = mills
            )
        )
        seekPlayerForPreview(mills)
    }

    private fun seekPlayerForPreview(mills: Long) {
        val bounds = _state.value.playbackInterval
        // A paused cursor can inspect the whole recording. Sending an out-of-range seek
        // to the clipped player would emit its clamped position and undo that preview.
        // Play reapplies A–B and seeks explicitly before starting the service.
        if (!audioPlayer.isPlaying() && bounds?.hasMarkers == true && bounds.seekPosition(mills) != mills) return
        audioPlayer.seek(mills)
    }

    private var playbackStartJob: Job? = null
    private var boundaryDragging = false
    fun setPlaybackMarker(value: Long, start: Boolean, moveCursor: Boolean = false) {
        if (_state.value.isRecording()) return
        val before = _state.value.playbackInterval ?: return
        val next = (if (moveCursor) before.markerForTap(value, start) else before.marker(value, start))
            ?: run { showInfoMessage(R.string.editor_range_invalid); return }
        audioPlayer.pause()
        _state.value = _state.value.copy(playbackInterval = next, showPause = false, showStop = true)
        if (!boundaryDragging) audioPlayer.setPlaybackInterval(next)
        if (moveCursor) seekToTime(value)
    }
    fun selectPlaybackRange(path: String, start: Long, end: Long) {
        if (_state.value.isRecording() || path != _state.value.recordPath) return
        val before = _state.value.playbackInterval?.takeIf { it.path == path } ?: return
        if (start < 0 || end > before.duration || start >= end) return
        val next = before.copy(a = start, b = end)
        playbackStartJob?.cancel()
        playbackStartJob = null
        audioPlayer.pause()
        _state.value = _state.value.copy(playbackInterval = next, showPause = false, showStop = true, isSeek = false)
        audioPlayer.setPlaybackInterval(next)
    }

    fun beginBoundaryDrag() { boundaryDragging = true; audioPlayer.pause() }
    fun endBoundaryDrag() { boundaryDragging = false; audioPlayer.setPlaybackInterval(_state.value.playbackInterval) }
    fun togglePlaybackRepeat() {
        val bounds = _state.value.playbackInterval ?: return
        val next = bounds.copy(repeat = !bounds.repeat)
        _state.value = _state.value.copy(playbackInterval = next)
        audioPlayer.setPlaybackInterval(next)
    }
    fun resetPlaybackMarkers() {
        val bounds = _state.value.playbackInterval ?: return
        val next = bounds.reset()
        _state.value = _state.value.copy(playbackInterval = next)
        audioPlayer.setPlaybackInterval(next)
    }
    fun setPlaybackViewport(position: Long, zoom: Float) {
        _state.value = _state.value.copy(playbackZoom = zoom)
        handleSeekProgress(position.coerceIn(0, _state.value.waveformState.durationMills))
    }

    suspend fun handlePlayClick() {
        if (!audioPlayer.isPlaying()) {
            val activeRecord = recordsDataSource.getActiveRecord()
            if (activeRecord != null) {
                withContext(mainDispatcher) {
                    if (prefs.activeRecordId != activeRecord.id || prefs.recordedRecordId >= 0 ||
                        _state.value.bottomBarState != BottomBarState.READY_TO_START_RECORDING) return@withContext
                    val bounds = _state.value.playbackInterval?.takeIf { it.path == activeRecord.path }
                    audioPlayer.setPlaybackInterval(bounds)
                    val position = bounds?.playPosition(_state.value.waveformState.progressMills) ?: _state.value.waveformState.progressMills
                    handleSeekProgress(position)
                    audioPlayer.seek(position)
                    //Start playback in Audio Playback Service
                    val context: Context = getApplication<Application>().applicationContext
                    AudioPlaybackService.startServiceForeground(
                        context = context,
                        name = activeRecord.name,
                        path = activeRecord.path,
                        durationMills = activeRecord.durationMills,
                        request = audioPlayer.prepareStart(), positionMs = position,
                    )
                }
            }
        } else {
            Timber.e("Playback did not started because already playing")
        }
    }

    fun handlePlaybackPauseClick() {
        playbackStartJob?.cancel()
        playbackStartJob = null
        audioPlayer.pause()
    }

    fun handlePlaybackStopClick() {
        playbackStartJob?.cancel()
        playbackStartJob = null
        audioPlayer.stop()
        // Stop is also meaningful while idle or waiting for the foreground service to start.
        _state.value = _state.value.copy(showPause = false, showStop = false)
        moveToStart()
    }

    /**
     * Applies the rate picked in the playback speed menu to the player right away, so it takes
     * effect mid-playback, and remembers it for the tracks played next.
     */
    fun handlePlaybackSpeedClick(speed: PlaybackSpeed) {
        audioPlayer.setPlaybackSpeed(speed.value)
        _state.value = _state.value.copy(playbackSpeed = speed)
    }

    // - If is playing, stop playback
    // - Start recording service
    /**
     * @param projectionResultCode result code of the MediaProjection consent dialog
     * @param projectionData its payload, non-null only when the user granted system audio capture
     */
    fun handleStartRecordingClick(
        projectionResultCode: Int = Activity.RESULT_CANCELED,
        projectionData: Intent? = null,
    ) {
        loadGeneration.incrementAndGet()
        playbackStartJob?.cancel()
        playbackStartJob = null
        audioPlayer.stop()
        val context: Context = getApplication<Application>().applicationContext

        // Start the recording service
        AudioRecordingService.startServiceForeground(context, projectionResultCode, projectionData)
    }

    fun handlePauseRecordingClick() {
        recordingService?.pauseRecording()
    }

    fun handleResumeRecordingClick() {
        recordingService?.resumeRecording()
    }

    fun handleStopRecordingClick() {
        recordingService?.stopRecording()
        _state.value = state.value.copy(
            waveformState = _state.value.waveformState.copy(
                isRecording = false,
                waveformDataOffset = 0,
            ),
            bottomBarState = BottomBarState.FINALIZING,
            keepScreenOn = false,
        )
    }

    fun handleOnDeleteRecordingProgressClick() {
        discardedRecordingId = recordingService?.recordingState?.value?.recordId?.takeIf { it >= 0 }
            ?: prefs.recordedRecordId.takeIf { it >= 0 }
        // Set the flag BEFORE stopping recording so handleRecordingStopped() sees it
        _state.value = state.value.copy(
            isDeleteRecordingProgressRequested = true,
            keepScreenOn = false,
        )
        recordingService?.stopRecording()
    }

    fun handleRestoreRecordFromRecycle(recordId: Long) {
        showLoadingProgress(true)
        viewModelScope.launch(ioDispatcher) {
            if (operations.restore(recordId).isSuccess) {
                prefs.activeRecordId = recordId
                val record = recordsDataSource.getRecord(recordId)
                showInfoMessage(R.string.msg_recording_restored, record?.name ?: "")
                updateState()
            } else {
                showInfoMessage(R.string.msg_operation_failed_generic)

                withContext(mainDispatcher) {
                    showLoadingProgress(false)
                }
            }
        }
    }

    private fun millsToProgress(mills: Long, duration: Long): Float {
        return if (duration <= 0) {
            0f
        } else {
            mills / duration.toFloat()
        }
    }

    fun moveToStart() {
        viewModelScope.launch(mainDispatcher) {
            handleSeekProgress(_state.value.playbackInterval?.takeIf { it.path == _state.value.recordPath }?.start ?: 0L)
        }
    }

    fun showLoadingProgress(value: Boolean) {
        _state.value = _state.value.copy(isShowLoadingProgress = value)
    }

    @SuppressWarnings("CyclomaticComplexMethod")
    override fun onAction(action: HomeScreenAction) {
        when (action) {
            HomeScreenAction.OnStartHomeScreen -> onStart()
            HomeScreenAction.EnterSinglePlayback -> audioPlayer.detachQueue()
            is HomeScreenAction.ConsumeLaunchRecording -> Unit // Owned by the Activity launch coordinator.
            is HomeScreenAction.LoadActiveRecordAndPlayAt -> {
                playbackStartJob?.cancel()
                playbackStartJob = viewModelScope.launch(mainDispatcher) {
                    updateState()
                    resetPlaybackMarkers()
                    handleSeekProgress(action.millis)
                    handlePlayClick()
                }
            }
            HomeScreenAction.LoadActiveRecordAndPlay -> {
                playbackStartJob?.cancel()
                playbackStartJob = viewModelScope.launch(ioDispatcher) {
                    updateState()
                    handlePlayClick()
                }
            }
            HomeScreenAction.OnStopHomeScreen -> onStop()
            is HomeScreenAction.ImportAudioFile -> importAudioFile(action.uri)
            is HomeScreenAction.ShareSelection -> shareSelection(action.textOnly)
            HomeScreenAction.ShareActiveRecord -> shareActiveRecord()
            HomeScreenAction.ShowActiveRecordInfo -> showActiveRecordInfo()
            HomeScreenAction.OpenActiveRecordWithAnotherApp -> openActiveRecordWithAnotherApp()
            is HomeScreenAction.DeleteRecord -> deleteRecord(action.recordId)
            is HomeScreenAction.SaveRecordAs -> saveRecordAs(action.recordId)
            is HomeScreenAction.RenameRecord -> renameRecord(action.recordId, action.newName)
            is HomeScreenAction.UpdateActiveRecordNameAndDescription -> {
                updateActiveRecordNameAndDescription(action.newName, action.newDescription, action.writeToFile, action.transcribe)
            }
            HomeScreenAction.OnSeekStart -> handleSeekStart()
            is HomeScreenAction.OnSeekProgress -> handleSeekProgress(action.mills)
            is HomeScreenAction.OnSeekEnd -> handleSeekEnd(action.mills)
            is HomeScreenAction.OnProgressBarStateChange -> handleProgressBarStateChange(action.value)
            is HomeScreenAction.SeekToTime -> seekToTime(action.millis)
            HomeScreenAction.ReloadEditedRecord -> viewModelScope.launch(ioDispatcher) { externalWaveforms.clear(); updateState() }
            HomeScreenAction.OnPauseClick -> handlePlaybackPauseClick()
            HomeScreenAction.OnPlayClick -> {
                _state.value = _state.value.copy(showStop = true)
                playbackStartJob?.cancel()
                playbackStartJob = viewModelScope.launch(ioDispatcher) {
                    handlePlayClick()
                }
            }
            HomeScreenAction.OnStopClick -> handlePlaybackStopClick()
            HomeScreenAction.TogglePlaybackRepeat -> togglePlaybackRepeat()
            HomeScreenAction.ResetPlaybackMarkers -> resetPlaybackMarkers()
            is HomeScreenAction.SelectPlaybackRange -> selectPlaybackRange(action.path, action.start, action.end)
            is HomeScreenAction.SetPlaybackMarker -> setPlaybackMarker(action.time, action.start, action.moveCursor)
            is HomeScreenAction.SetPlaybackViewport -> setPlaybackViewport(action.position, action.zoom)
            HomeScreenAction.BeginBoundaryDrag -> beginBoundaryDrag()
            HomeScreenAction.EndBoundaryDrag -> endBoundaryDrag()
            is HomeScreenAction.OnPlaybackSpeedClick -> handlePlaybackSpeedClick(action.speed)
            //Recording
            is HomeScreenAction.OnStartRecordingClick -> {
                handleStartRecordingClick(action.projectionResultCode, action.projectionData)
            }
            HomeScreenAction.OnPauseRecordingClick -> handlePauseRecordingClick()
            HomeScreenAction.OnResumeRecordingClick -> handleResumeRecordingClick()
            HomeScreenAction.OnStopRecordingClick -> handleStopRecordingClick()
            HomeScreenAction.OnDeleteRecordingProgressClick -> handleOnDeleteRecordingProgressClick()
            is HomeScreenAction.RestoreRecordFromRecycle -> handleRestoreRecordFromRecycle(action.recordId)
            is HomeScreenAction.SetBluetoothMicEnabled -> {
                viewModelScope.launch {
                    audioManagerHelper.enableBluetoothMic(action.enabled)
                }
            }
            is HomeScreenAction.SelectBluetoothDevice -> {
                audioManagerHelper.selectBluetoothDevice(action.device)
            }
            is HomeScreenAction.SetAlwaysUseBluetoothMic -> {
                prefs.alwaysUseBluetoothMic = action.enabled
                _state.value = _state.value.copy(alwaysUseBluetoothMic = action.enabled)
                if (action.enabled && _state.value.isBluetoothMicAvailable
                    && !_state.value.isBluetoothMicEnabled
                ) {
                    bluetoothAutoEnableRequested = true
                    viewModelScope.launch {
                        audioManagerHelper.enableBluetoothMic(true)
                    }
                }
            }
            HomeScreenAction.DismissLostRecordsDialog -> dismissLostRecordsDialog()
            is HomeScreenAction.DismissRenameAfterRecordingDialog -> {
                dismissRenameAfterRecordingDialog(action.dontAskAgain)
            }
            is HomeScreenAction.SetRenameAfterRecordingPreference -> {
                if (action.dontAskAgain) prefs.askToRenameAfterRecordingStopped = false
            }
            HomeScreenAction.DiscardNewRecording -> {
                val id = _state.value.renameAfterRecordingId
                if (id >= 0 && !_state.value.isSavingRecording) {
                    _state.value = _state.value.copy(showRenameAfterRecordingDialog = false, renameAfterRecordingId = -1)
                    moveRecordToRecycle(id)
                }
            }
            HomeScreenAction.ToggleSkipSilence -> audioPlayer.setSkipSilenceEnabled(!audioPlayer.getSkipSilenceEnabled())
            HomeScreenAction.ToggleFileFlag -> toggleFileFlag()
            HomeScreenAction.RestoreBrokenRecord -> restoreBrokenRecord()
            HomeScreenAction.DismissBrokenRecordDialog -> dismissBrokenRecordDialog()
            HomeScreenAction.DismissLocalStorageInfoDialog -> dismissLocalStorageInfoDialog()
            HomeScreenAction.ShowDescriptionDialog -> showDescriptionDialog()
            is HomeScreenAction.SaveActiveRecordDescription -> saveActiveRecordDescription(action.description, action.writeToFile)
            HomeScreenAction.DismissDescriptionDialog -> dismissDescriptionDialog()
        }
    }

    private fun dismissRenameAfterRecordingDialog(dontAskAgain: Boolean) {
        // Surface the one-time local storage info once the rename prompt is out of the way,
        // so the two dialogs are shown sequentially rather than stacked.
//        val showLocalStorageInfo = !prefs.isLocalStorageInfoShown
        _state.value = _state.value.copy(
            showRenameAfterRecordingDialog = false,
//            showLocalStorageInfoDialog = showLocalStorageInfo,
        )
        if (dontAskAgain) {
            prefs.askToRenameAfterRecordingStopped = false
        }
        viewModelScope.launch(ioDispatcher) { updateState(false) }
    }

    private fun toggleFileFlag() {
        val id = _state.value.recordId
        viewModelScope.launch(ioDispatcher) {
            val record = recordsDataSource.getRecord(id) ?: return@launch
            val updated = record.copy(isBookmarked = !record.isBookmarked)
            if (recordsDataSource.setFlag(id, updated.isBookmarked)) {
                withContext(mainDispatcher) {
                    if (_state.value.recordId == id) _state.value = _state.value.copy(isBookmarked = updated.isBookmarked)
                }
            }
        }
    }

    private fun dismissLostRecordsDialog() {
        _state.value = _state.value.copy(
            showLostRecordsDialog = false,
            lostRecord = null
        )
    }

    /**
     * Checks if a previous recording was interrupted (e.g., by device reboot)
     * and shows a dialog to restore or delete the broken record.
     */
    private suspend fun checkForBrokenRecords() {
        // Recording was in progress but the app restarted - recording was interrupted
        withContext(ioDispatcher) {
            // Wait for the binding: an unbound widget capture may still be reserving its row.
            // The process-start reset clears stale preferences; Room owns unfinished recovery.
            if (recordingService?.recordingState?.value?.isRecording() != false) return@withContext
            val brokenRecords = recordsDataSource.getBrokenRecords()
                .filter { it.id != prefs.recordedRecordId }
            if (brokenRecords.isNotEmpty()) {
                // Show the last broken record for restoration
                val brokenRecord = brokenRecords.last()
                Timber.d("Broken record detected: id=${brokenRecord.id}, name=${brokenRecord.name}, path=${brokenRecord.path}")
                analyticsTracker.trackBrokenRecordDetected(
                    format = brokenRecord.format,
                    count = brokenRecords.size,
                )
                withContext(mainDispatcher) publishRecovery@ {
                    if (recordingService?.recordingState?.value?.isRecording() != false ||
                        brokenRecord.id == prefs.recordedRecordId) return@publishRecovery
                    _state.value = _state.value.copy(
                        showBrokenRecordDialog = true,
                        brokenRecord = brokenRecord,
                    )
                }
            }
        }
    }

    private fun restoreBrokenRecord() {
        val brokenRecord = _state.value.brokenRecord ?: return
        dismissBrokenRecordDialog()
        showLoadingProgress(true)
        viewModelScope.launch(ioDispatcher) {
            val context: Context = getApplication<Application>().applicationContext
            val success = recordsDataSource.restoreBrokenRecord(brokenRecord.id)
            if (success) {
                analyticsTracker.trackBrokenRecordRestoreSuccess(format = brokenRecord.format)
                prefs.activeRecordId = brokenRecord.id
                updateState()
                // Trigger waveform decoding for the restored record
                val restoredRecord = recordsDataSource.getRecord(brokenRecord.id)
                restoredRecord?.let {
                    decodeRecord(it.id, it.path, it.durationMills)
                }
                showInfoMessage(
                    context.getString(R.string.msg_broken_record_restored, brokenRecord.name)
                )
            } else {
                analyticsTracker.trackBrokenRecordRestoreFailed(format = brokenRecord.format)
                withContext(mainDispatcher) {
                    showLoadingProgress(false)
                }
                handleError(context.getString(R.string.error_broken_record_restore_failed))
            }
        }
    }

    private fun dismissBrokenRecordDialog() {
        _state.value = _state.value.copy(
            showBrokenRecordDialog = false,
            brokenRecord = null,
        )
    }

    private fun dismissLocalStorageInfoDialog() {
//        prefs.isLocalStorageInfoShown = true
//        _state.value = _state.value.copy(showLocalStorageInfoDialog = false)
    }

    /**
     * Shows the one-time info that recordings are stored locally only and will be lost if the
     * app is deleted or its data is reset. Triggered right after the first recording is saved.
     */
    private suspend fun maybeShowLocalStorageInfoDialog() {
//        if (!prefs.isLocalStorageInfoShown) {
//            withContext(mainDispatcher) {
//                _state.value = _state.value.copy(showLocalStorageInfoDialog = true)
//            }
//        }
    }

    private fun emitEvent(event: HomeScreenEvent) {
        viewModelScope.launch {
            _event.emit(event)
        }
    }

    override fun onCleared() {
        cleared = true
        try {
            // AudioManagerHelper is a singleton and the recording foreground service keeps
            // capturing from the Bluetooth mic after the UI is destroyed. A full release()
            // here clears the communication device and resets the routing state, so on the
            // next launch the mic switch would show as off even though the Bluetooth
            // recording is still running. While a recording is in progress, only stop
            // observing device changes and leave the routing untouched.
            val live = recordingService?.recordingState?.value
            val isRecordingActive = recordingOwnership.active.value || prefs.recordedRecordId >= 0 || live?.let {
                it.isRecording() || it.recordingState == RecordingState.STARTING || it.recordingState == RecordingState.FINALIZING
            } == true
            if (isRecordingActive) {
                audioManagerHelper.unregister()
            } else {
                audioManagerHelper.release()
            }
        } catch (e: Exception) {
            Timber.e(e, "Error releasing AudioManagerHelper")
        }
        services.close()
    }
}


data class HomeScreenState(
    val skipSilence: Boolean = false,
    val recordId: Long = -1,
    val isBookmarked: Boolean = false,
    val renameAfterRecordingId: Long = -1,
    val isSavingRecording: Boolean = false,
    val waveformState: WaveformState = WaveformState(),
    val startTime: String = "",
    val endTime: String = "",
    val time: String = TimeUtils.formatTimeIntervalHourMinSec2(0),
    //Progress is value between 0 - 1f
    val progress: Float = 0f,
    val recordName: String = "",
    val recordDescription: String = "",
    val recordFormat: String = "",
    val recordPath: String = "",
    val recordInfo: String = "",
    val isShowWaveform: Boolean = false,
    // Indicates loading progress
    val isShowLoadingProgress: Boolean = false,
    // Indicates waveform decoding in progress
    val isShowRecordProcessing: Boolean = false,
    // Indicates audio file import in progress
    val isShowImportProgress: Boolean = false,
    val isStopRecordingButtonAvailable: Boolean = false,
    val bottomBarState: BottomBarState = BottomBarState.READY_TO_START_RECORDING,
    val showPause: Boolean = false,
    val showStop: Boolean = false,
    /** The playback rate selected in the speed menu and applied to the player. */
    val playbackSpeed: PlaybackSpeed = PlaybackSpeed.NORMAL,
    val playbackInterval: PlaybackInterval? = null,
    val playbackZoom: Float = 0f,
    val queueCounter: String = "",
    val launchRecordingRequest: com.dimowner.audiorecorder.v2.app.AppLaunchRequest? = null,
    val isSeek: Boolean = false,
    val isDeleteRecordingProgressRequested: Boolean = false,
    // Bluetooth mic state
    val isBluetoothMicAvailable: Boolean = false,
    val isBluetoothMicEnabled: Boolean = false,
    val bluetoothDeviceName: String? = null,
    val connectedBluetoothDevices: List<BluetoothDeviceInfo> = emptyList(),
    val selectedBluetoothDevice: BluetoothDeviceInfo? = null,
    val alwaysUseBluetoothMic: Boolean = false,
    // Audio source selection
    val selectedAudioSource: AudioSource = AudioSource.MIC,
    /**
     * Whether the next recording captures system audio rather than a microphone. The screen needs
     * this to know it must collect MediaProjection consent before starting, which only an
     * Activity can do.
     */
    val isSystemAudioRecordingSelected: Boolean = false,
    // Lost records
    val showLostRecordsDialog: Boolean = false,
    val lostRecord: Record? = null,
    // Keep screen on during recording
    val keepScreenOn: Boolean = false,
    // Show rename dialog after recording stopped
    val showRenameAfterRecordingDialog: Boolean = false,
    // Show description edit dialog
    val showDescriptionDialog: Boolean = false,
    val descriptionRecordId: Long = -1,
    val descriptionInitialText: String = "",
    val descriptionRecordFormat: String = "",
    val descriptionRecordPath: String = "",
    val isSavingDescription: Boolean = false,
    val saveDescriptionToFile: Boolean = true,
    // Broken record detection and restoration
    val showBrokenRecordDialog: Boolean = false,
    val brokenRecord: Record? = null,
    // One-time info that recordings are stored locally only
//    val showLocalStorageInfoDialog: Boolean = false,
) {
    fun isRecording(): Boolean {
        return this.bottomBarState == BottomBarState.RECORDING || this.bottomBarState == BottomBarState.PAUSED
    }
}

enum class BottomBarState {
    READY_TO_START_RECORDING,
    RECORDING,
    PAUSED,
    FINALIZING,
}

sealed class HomeScreenAction {
    data object EnterSinglePlayback : HomeScreenAction()
    data class ConsumeLaunchRecording(val requestId: Long) : HomeScreenAction()
    data class SeekToTime(val millis: Long) : HomeScreenAction()
    data object ReloadEditedRecord : HomeScreenAction()
    data object OnStartHomeScreen : HomeScreenAction()
    data class LoadActiveRecordAndPlayAt(val millis: Long) : HomeScreenAction()
    data object LoadActiveRecordAndPlay : HomeScreenAction()
    data object OnStopHomeScreen : HomeScreenAction()
    data class ImportAudioFile(val uri: Uri) : HomeScreenAction()
    data class ShareSelection(val textOnly: Boolean) : HomeScreenAction()
    data object ShareActiveRecord : HomeScreenAction()
    data object ShowActiveRecordInfo : HomeScreenAction()
    data object OpenActiveRecordWithAnotherApp : HomeScreenAction()
    data class DeleteRecord(val recordId: Long) : HomeScreenAction()
    data class RestoreRecordFromRecycle(val recordId: Long) : HomeScreenAction()
    data class SaveRecordAs(val recordId: Long) : HomeScreenAction()
    data class RenameRecord(val recordId: Long, val newName: String) : HomeScreenAction()
    data class UpdateActiveRecordNameAndDescription(val newName: String, val newDescription: String, val writeToFile: Boolean, val transcribe: Boolean = false) : HomeScreenAction()
    data object OnSeekStart : HomeScreenAction()
    data object OnPlayClick : HomeScreenAction()
    data object ToggleSkipSilence : HomeScreenAction()
    data object ToggleFileFlag : HomeScreenAction()
    data object DiscardNewRecording : HomeScreenAction()
    data class SetRenameAfterRecordingPreference(val dontAskAgain: Boolean) : HomeScreenAction()
    data object TogglePlaybackRepeat : HomeScreenAction()
    data object ResetPlaybackMarkers : HomeScreenAction()
    data class SelectPlaybackRange(val path: String, val start: Long, val end: Long) : HomeScreenAction()
    data object BeginBoundaryDrag : HomeScreenAction()
    data object EndBoundaryDrag : HomeScreenAction()
    data class SetPlaybackMarker(val time: Long, val start: Boolean, val moveCursor: Boolean = false) : HomeScreenAction()
    data class SetPlaybackViewport(val position: Long, val zoom: Float) : HomeScreenAction()
    data object OnPauseClick : HomeScreenAction()
    data object OnStopClick : HomeScreenAction()
    data class OnPlaybackSpeedClick(val speed: PlaybackSpeed) : HomeScreenAction()
    /**
     * [projectionData] carries MediaProjection consent and is set only when the recording is to
     * capture system audio; microphone recordings leave it null.
     */
    data class OnStartRecordingClick(
        val projectionResultCode: Int = Activity.RESULT_CANCELED,
        val projectionData: Intent? = null,
    ) : HomeScreenAction()
    data object OnPauseRecordingClick : HomeScreenAction()
    data object OnResumeRecordingClick : HomeScreenAction()
    data object OnStopRecordingClick : HomeScreenAction()
    data object OnDeleteRecordingProgressClick : HomeScreenAction()
    data class OnSeekProgress(val mills: Long) : HomeScreenAction()
    data class OnSeekEnd(val mills: Long) : HomeScreenAction()
    data class OnProgressBarStateChange(val value: Float) : HomeScreenAction()
    data class SetBluetoothMicEnabled(val enabled: Boolean) : HomeScreenAction()
    data class SelectBluetoothDevice(val device: BluetoothDeviceInfo?) : HomeScreenAction()
    data class SetAlwaysUseBluetoothMic(val enabled: Boolean) : HomeScreenAction()
    data object DismissLostRecordsDialog : HomeScreenAction()
    data class DismissRenameAfterRecordingDialog(val dontAskAgain: Boolean) : HomeScreenAction()
    data object RestoreBrokenRecord : HomeScreenAction()
    data object DismissBrokenRecordDialog : HomeScreenAction()
    data object DismissLocalStorageInfoDialog : HomeScreenAction()
    data object ShowDescriptionDialog : HomeScreenAction()
    data class SaveActiveRecordDescription(val description: String, val writeToFile: Boolean) : HomeScreenAction()
    data object DismissDescriptionDialog : HomeScreenAction()
}

sealed class HomeScreenEvent {
    data class RecordMovedToRecycleSnack(val recordId: Long, val recordName: String?) :
        HomeScreenEvent()
    data object ShowImportErrorError : HomeScreenEvent()
    data class ShowErrorSnack(val message: String) : HomeScreenEvent()
    data class ShowInfoSnack(val message: String) : HomeScreenEvent()
    data class RecordInformationEvent(val recordInfo: RecordInfoState) : HomeScreenEvent()
}
