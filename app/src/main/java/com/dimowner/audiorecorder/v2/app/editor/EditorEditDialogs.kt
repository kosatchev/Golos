package com.dimowner.audiorecorder.v2.app.editor

import androidx.core.content.edit
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.DialogProperties
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.home.PlaybackActionButton
import com.dimowner.audiorecorder.v2.app.home.formatPlaybackPosition
import com.dimowner.audiorecorder.v2.editing.*

private class TransitionFields(private val preferences: SharedPreferences, private val key: String) {
    var first by mutableStateOf(preferences.getBoolean("$key.first", true))
        private set
    var second by mutableStateOf(preferences.getBoolean("$key.second", true))
        private set
    var text by mutableStateOf(preferences.getInt("$key.ms", 10).toString())
        private set
    val milliseconds get() = text.toIntOrNull()?.takeIf { it in 1..1000 } ?: 10
    fun valid(twoEdges: Boolean) = !(first || twoEdges && second) || text.toIntOrNull()?.let { it in 1..1000 } == true
    fun first(value: Boolean) { first = value; preferences.edit { putBoolean("$key.first", value) } }
    fun second(value: Boolean) { second = value; preferences.edit { putBoolean("$key.second", value) } }
    fun text(value: String) {
        text = value
        value.toIntOrNull()?.takeIf { it in 1..1000 }?.let { preferences.edit { putInt("$key.ms", it) } }
    }
}
@Composable private fun transitionFields(key: String): TransitionFields {
    val context = LocalContext.current
    return remember(context, key) { TransitionFields(context.getSharedPreferences("editor-transitions", 0), key) }
}
@Composable private fun Toggle(label: String, value: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange, enabled = enabled)
    }
}
@Composable private fun DurationControl(fields: TransitionFields, enabled: Boolean, twoEdges: Boolean = false) {
    val active = fields.first || twoEdges && fields.second
    OutlinedTextField(fields.text, fields::text, Modifier.fillMaxWidth(), singleLine = true,
        enabled = enabled && active, label = { Text(stringResource(R.string.editor_transition_ms)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = !fields.valid(twoEdges),
        supportingText = { if (!fields.valid(twoEdges)) Text(stringResource(R.string.editor_transition_invalid)) })
}
@Composable private fun PreviewButton(state: AudioEditorState, enabled: Boolean, onPreview: () -> Unit) {
    if (state.previewPreparing) LinearProgressIndicator(Modifier.fillMaxWidth())
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        PlaybackActionButton(onClick = onPreview, isPlaying = state.isPlaying || state.previewPreparing,
            enabled = enabled || state.isPlaying || state.previewPreparing)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun GainDialog(state: AudioEditorState, onCheck: (LevelChange) -> Unit,
    onPreview: (LevelChange) -> Unit, onAuto: () -> Unit, onDismiss: () -> Unit, onApply: (LevelChange) -> Unit) {
    var db by rememberSaveable { mutableFloatStateOf(0f) }
    val fields = transitionFields("level")
    var mute by rememberSaveable { mutableStateOf(false) }
    var compatible by rememberSaveable { mutableStateOf(false) }
    val packetAvailable = state.exportProfile?.packetSilence == true && state.draft?.segments?.canCopyPackets == true
    val packetMode = mute && compatible && packetAvailable
    val options = LevelChange(db, mute = mute, smooth = fields.first && !packetMode,
        milliseconds = fields.milliseconds, compatibleFrames = packetMode)
    val enabled = !state.isPlaying && !state.previewPreparing && !state.analyzing
    val valid = packetMode || fields.valid(false)
    var appliedAutoRevision by remember { mutableIntStateOf(state.autoGainRevision) }
    LaunchedEffect(state.autoGainRevision) {
        if (state.autoGainRevision != appliedAutoRevision) {
            appliedAutoRevision = state.autoGainRevision
            db = state.autoGainDb; mute = false
        }
    }
    LaunchedEffect(options, valid, state.analyzing) { if (valid && !state.analyzing) onCheck(options) }
    AlertDialog(onDismissRequest = onDismiss,
        modifier = Modifier.padding(horizontal = 12.dp).widthIn(max = 560.dp).fillMaxWidth(),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text(stringResource(R.string.editor_gain)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.editor_gain_db, db), style = MaterialTheme.typography.titleLarge)
                if (state.gainClipping == true) TooltipBox(
                    positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                    tooltip = { PlainTooltip { Text(stringResource(R.string.editor_gain_clipping)) } }, state = rememberTooltipState()) {
                    Icon(Icons.Default.Warning, stringResource(R.string.editor_gain_clipping), tint = MaterialTheme.colorScheme.error)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (state.draft?.selection?.hasMarkers == true) R.string.editor_scope_selection else R.string.editor_scope_all), Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onAuto, enabled = enabled) { Text(stringResource(R.string.editor_auto_gain)) }
            }
            if (state.analyzing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.analysisError.isNotEmpty()) Text(state.analysisError, color = MaterialTheme.colorScheme.error)
            Slider(db, { db = kotlin.math.round(it * 2) / 2 }, valueRange = -24f..24f, enabled = enabled && !mute)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(mute, { mute = it }, enabled = enabled)
                Text(stringResource(R.string.editor_mute), Modifier.weight(1f))
                Checkbox(compatible, { compatible = it }, enabled = enabled && mute && packetAvailable)
                Text(stringResource(R.string.editor_compatible_frames), Modifier.weight(1f))
            }
            if (packetMode) Text(stringResource(R.string.editor_packet_mute_help), style = MaterialTheme.typography.bodySmall)
            Toggle(stringResource(R.string.editor_smooth_level), fields.first && !packetMode, enabled && !packetMode, fields::first)
            DurationControl(fields, enabled && !packetMode)
            if (fields.first && valid && !packetMode) Text(stringResource(R.string.editor_effective_edges,
                effectiveTransition(fields.milliseconds, state.draft!!.selection.length.toDouble())), style = MaterialTheme.typography.bodySmall)
            if (state.gainCheckFailed) Text(stringResource(R.string.editor_gain_check_failed), color = MaterialTheme.colorScheme.error)
            PreviewButton(state, valid && !state.analyzing) { onPreview(options) }
        } }, confirmButton = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(0.8f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.editor_cancel), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = { onApply(options) }, enabled = valid && !state.analyzing && (mute || db != 0f),
                    modifier = Modifier.weight(1.1f), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.editor_gain_apply), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            }
        })
}

@Composable internal fun CutDialog(state: AudioEditorState, deleting: Boolean, onDismiss: () -> Unit,
    onPreviewTrim: (CutTransitions) -> Unit, onPreviewDelete: (JoinTransition) -> Unit,
    onTrim: (CutTransitions) -> Unit, onDelete: (JoinTransition) -> Unit) {
    val draft = state.draft ?: return
    val fields = transitionFields(if (deleting) "delete" else "trim")
    val join = JoinTransition(fields.first, fields.milliseconds)
    val trim = CutTransitions(fields.first, fields.second, fields.milliseconds)
    val next = remember(draft, deleting, join, trim) { runCatching { if (deleting) draft.deleteSelection(join) else draft.trim(trim) }.getOrNull() }
    val valid = fields.valid(!deleting) && next != null
    val enabled = !state.isPlaying && !state.previewPreparing
    val left = draft.selection.start > 0
    val right = draft.selection.end < draft.selection.duration
    val transition = if (deleting && left && right) joinOverlapUs(draft.segments.slice(0, draft.selection.start).timelineUs,
        draft.segments.slice(draft.selection.end, draft.selection.duration).timelineUs, join) / 1000.0
        else effectiveTransition(fields.milliseconds, if (deleting) (next?.segments?.timelineUs ?: 1000) / 1000.0 else draft.selection.length.toDouble())
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(if (deleting) R.string.editor_delete_title else R.string.editor_trim_title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (deleting) Toggle(stringResource(when {
                left && right -> R.string.editor_crossfade
                left -> R.string.editor_fade_out
                else -> R.string.editor_fade_in
            }), fields.first, enabled, fields::first)
            else {
                Toggle(stringResource(R.string.editor_fade_in), fields.first, enabled, fields::first)
                Toggle(stringResource(R.string.editor_fade_out), fields.second, enabled, fields::second)
            }
            DurationControl(fields, enabled, !deleting)
            if (valid && (fields.first || !deleting && fields.second)) Text(stringResource(
                if (deleting && left && right) R.string.editor_effective_overlap else R.string.editor_effective_edges,
                transition), style = MaterialTheme.typography.bodySmall)
            if (next != null) Text(stringResource(R.string.editor_result_duration,
                formatPlaybackPosition(next.selection.duration, next.selection.duration >= 3_600_000)), style = MaterialTheme.typography.bodySmall)
            PreviewButton(state, valid) { if (deleting) onPreviewDelete(join) else onPreviewTrim(trim) }
        } }, confirmButton = { TextButton(onClick = { if (deleting) onDelete(join) else onTrim(trim) }, enabled = valid) {
            Text(stringResource(if (deleting) R.string.editor_delete_apply else R.string.editor_trim_apply))
        } }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.editor_cancel)) } })
}

@Composable internal fun PauseCutDialog(state: AudioEditorState, onAnalyze: () -> Unit,
    onPreview: () -> Unit, onDismiss: () -> Unit, onApply: () -> Unit) {
    LaunchedEffect(Unit) { onAnalyze() }
    val plan = state.pausePlan?.takeIf { it.before == state.draft }
    val ready = !state.analyzing && plan?.cuts?.isNotEmpty() == true
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.editor_cut_pauses)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(if (state.draft?.selection?.hasMarkers == true) R.string.editor_scope_selection else R.string.editor_scope_all),
                style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.editor_pause_help))
            if (state.analyzing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.analysisError.isNotEmpty()) {
                Text(state.analysisError, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = onAnalyze) { Text(stringResource(R.string.editor_analyze_again)) }
            }
            if (plan != null) {
                Text(if (plan.cuts.isEmpty()) stringResource(R.string.editor_no_pauses) else
                    stringResource(R.string.editor_pauses_result, plan.cuts.size, plan.removedMs / 1000f))
                Text(stringResource(R.string.editor_result_duration,
                    formatPlaybackPosition(plan.after.selection.duration, plan.after.selection.duration >= 3_600_000)))
                PreviewButton(state, ready, onPreview)
            }
        } },
        confirmButton = { TextButton(onClick = onApply, enabled = ready) { Text(stringResource(R.string.editor_cut_pauses)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.editor_cancel)) } })
}
