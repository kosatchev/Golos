package com.dimowner.audiorecorder.v2.app.settings

import android.os.Build
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.ComposableLifecycle
import com.dimowner.audiorecorder.v2.app.ScrollableTitleBar
import com.dimowner.audiorecorder.v2.app.components.MAX_CONTENT_WIDTH_NARROW
import com.dimowner.audiorecorder.v2.data.model.AudioSource
import com.dimowner.audiorecorder.v2.library.LibraryStorageSettings

/** One layout and the same preference controls for onboarding and ordinary settings. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun SettingsPage(initialSetup: Boolean, uiState: SettingsState,
    onAction: (SettingsScreenAction) -> Unit, onBack: () -> Unit,
    onNameConstructor: () -> Unit, onFinishSetup: () -> Unit = {}, onTrash: () -> Unit = {}) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var info by remember { mutableStateOf<AnnotatedString?>(null) }
    var message by remember { mutableStateOf("") }
    var taps by remember { mutableIntStateOf(0) }
    val scroll = TopAppBarDefaults.enterAlwaysScrollBehavior()
    ComposableLifecycle { _, event ->
        if (event == Lifecycle.Event.ON_START) onAction(SettingsScreenAction.InitSettingsScreen)
        if (event == Lifecycle.Event.ON_RESUME) onAction(SettingsScreenAction.RefreshNameFormat)
    }
    Scaffold(contentWindowInsets = WindowInsets.safeDrawing,
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = { ScrollableTitleBar(stringResource(if (initialSetup) R.string.setup else R.string.settings), onBack, scroll) },
        bottomBar = {
            if (initialSetup) Surface(tonalElevation = 3.dp) {
                Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                    Button(onClick = { onAction(SettingsScreenAction.ExecuteFirstRun); onFinishSetup() },
                        modifier = Modifier.widthIn(max = MAX_CONTENT_WIDTH_NARROW).fillMaxWidth()) {
                        Text(stringResource(R.string.settings_start))
                    }
                }
            }
        }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = MAX_CONTENT_WIDTH_NARROW).fillMaxWidth().fillMaxHeight()
                .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                SettingsSection(stringResource(R.string.settings_files)) {
                    LibraryStorageSettings()
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    DropDownSetting(uiState.nameFormats, uiState.selectedNameFormat,
                        { onAction(SettingsScreenAction.SetNameFormat(it)) }, onNameConstructor,
                        uiState.recordingSettings.firstOrNull { it.recordingFormat.isSelected }?.recordingFormat?.value
                            ?: com.dimowner.audiorecorder.v2.data.model.RecordingFormat.M4a)
                    AuthorNameSettingRow(uiState.recordAuthorName, onAction)
                    if (!initialSetup) SettingsItemCheckBox(uiState.isShowRenameDialog, stringResource(R.string.ask_to_rename),
                        R.drawable.ic_rename_prompt, { onAction(SettingsScreenAction.SetShowRenamingDialog(it)) })
                }
                SettingsSection(stringResource(R.string.settings_recording)) {
                    val sourceInfo = htmlStringResource(R.string.info_audio_source_html)
                    PreferenceChoice(stringResource(R.string.audio_source), uiState.selectedAudioSource,
                        uiState.audioSourceOptions.map { source -> PreferenceOption(source, sourceLabel(source), sourceDescription(source)) },
                        R.drawable.ic_audiotrack, enabled = uiState.isRecordingSettingEditable,
                        onInfo = { info = sourceInfo }, onSelect = { onAction(SettingsScreenAction.SetAudioSource(it)) })
                    RecordSettingsPanel(uiState.recordingSettings, uiState.isRecordingSettingEditable, onAction, { info = it })
                    MaxDurationSettingRow(uiState.maxRecordingDurationMinutes, onAction, enabled = uiState.isRecordingSettingEditable)
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    Text(stringResource(R.string.size_per_min, uiState.sizePerMin), Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { onAction(SettingsScreenAction.ResetRecordingSettings) }, enabled = uiState.isRecordingSettingEditable,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
                        Text(stringResource(R.string.settings_restore_recording))
                    }
                }
                SettingsSection(stringResource(R.string.settings_appearance)) {
                    SettingsItemCheckBox(uiState.isDarkTheme, stringResource(R.string.dark_theme), R.drawable.ic_dark_mode,
                        { onAction(SettingsScreenAction.SetDarkTheme(it)) })
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SettingsItemCheckBox(uiState.isDynamicColors,
                        stringResource(R.string.dynamic_theme_colors), R.drawable.ic_palette_outline,
                        { onAction(SettingsScreenAction.SetDynamicTheme(it)) })
                    if (!initialSetup) SettingsItemCheckBox(uiState.isKeepScreenOn, stringResource(R.string.keep_screen_on),
                        R.drawable.ic_lightbulb_on, { onAction(SettingsScreenAction.SetKeepScreenOn(it)) })
                }
                if (!initialSetup) SettingsSection(stringResource(R.string.settings_maintenance)) {
                    PreferenceRow(stringResource(R.string.trash), icon = R.drawable.ic_delete, onClick = onTrash)
                    PreferenceRow(stringResource(R.string.rate_app), icon = R.drawable.ic_thumbs, onClick = { rateApp(context) })
                    PreferenceRow(stringResource(R.string.request), icon = R.drawable.ic_chat_bubble,
                        onClick = { requestFeature(context) { message = it } })
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    val statistics = listOf(
                        stringResource(R.string.total_record_count, uiState.totalRecordCount),
                        stringResource(R.string.total_duration, formatAvailableRecordingTime(uiState.totalRecordDuration, resources)),
                        stringResource(R.string.available_space, "${formatAvailableRecordingTime(uiState.availableSpaceMills, resources)} (${Formatter.formatShortFileSize(context, uiState.availableSpaceBytes)})"))
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        statistics.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    if (uiState.isLegacyAppUser) LegacyAppSwitchPanel(onSwitch = { onAction(SettingsScreenAction.SetAppV2(false)) })
                    PreferenceRow(uiState.appName, value = uiState.appVersion, onClick = {
                        if (!uiState.isLegacyAppUser) {
                            taps++
                            if (taps >= 10) { onAction(SettingsScreenAction.UnlockLegacyAppSwitch); taps = 0 }
                            else if (taps >= 5) Toast.makeText(context, "${10 - taps}", Toast.LENGTH_SHORT).show()
                        }
                    }, trailing = {})
                }
            }
        }
    }
    info?.let { text -> AlertDialog(onDismissRequest = { info = null }, text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = { info = null }) { Text(stringResource(R.string.library_done)) } }) }
    if (message.isNotBlank()) AlertDialog(onDismissRequest = { message = "" }, text = { Text(message) },
        confirmButton = { TextButton(onClick = { message = "" }) { Text(stringResource(R.string.library_done)) } })
}

@Composable private fun sourceLabel(source: AudioSource) = stringResource(when (source) {
    AudioSource.DEFAULT -> R.string.audio_source_default
    AudioSource.MIC -> R.string.audio_source_mic
    AudioSource.VOICE_COMMUNICATION -> R.string.audio_source_voice_communication
    AudioSource.UNPROCESSED -> R.string.audio_source_unprocessed
    AudioSource.SYSTEM_AUDIO -> R.string.audio_source_system
})
@Composable private fun sourceDescription(source: AudioSource) = stringResource(when (source) {
    AudioSource.DEFAULT -> R.string.settings_source_default
    AudioSource.MIC -> R.string.settings_source_mic
    AudioSource.VOICE_COMMUNICATION -> R.string.settings_source_voice
    AudioSource.UNPROCESSED -> R.string.settings_source_raw
    AudioSource.SYSTEM_AUDIO -> R.string.settings_source_system
})
