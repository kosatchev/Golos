package com.dimowner.audiorecorder.v2.app.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dimowner.audiorecorder.R

@Composable
fun EditablePlaybackTime(position: Long, duration: Long, enabled: Boolean, source: String, onSeek: (Long) -> Unit,
    onEditingChanged: (Boolean) -> Unit = {}, onBoundsChanged: (Rect) -> Unit = {}, showMillis: Boolean = true, textScale: Float = 1f) {
    val displayed = playbackTimeFields(position, duration, showMillis)
    val count = displayed.size
    var editing by remember(source, enabled, count, showMillis) { mutableStateOf(false) }
    var values by remember(source, count) { mutableStateOf(emptyList<TextFieldValue>()) }
    var initialField by remember { mutableIntStateOf(0) }
    var hadFocus by remember { mutableStateOf(false) }
    val focus = remember(source, count) { List(count) { FocusRequester() } }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val hasHours = duration >= 3_600_000
    val fontSize = (if (hasHours) 38.sp else 48.sp) * textScale
    val style = MaterialTheme.typography.titleLarge.copy(fontSize = fontSize, lineHeight = fontSize * 1.2f,
        fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    val parsed = parsePlaybackTimeFields(values.map { it.text }, duration, showMillis)
    val finish: (Boolean) -> Unit = endEditing@ { apply ->
        val target = if (apply) parsePlaybackTimeFields(values.map { it.text }, duration, showMillis) ?: return@endEditing else null
        editing = false
        hadFocus = false
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        if (target != null) onSeek(target)
    }
    BackHandler(editing) { finish(false) }
    LaunchedEffect(editing) {
        onEditingChanged(editing)
        if (editing) { focus[initialField].requestFocus(); keyboard?.show() }
    }
    val labels = (if (hasHours) listOf(R.string.playback_time_hours) else emptyList()) +
        listOf(R.string.playback_time_minutes, R.string.playback_time_seconds) +
        (if (showMillis) listOf(R.string.playback_time_milliseconds) else emptyList())
    Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            modifier = Modifier.onGloballyPositioned { onBoundsChanged(it.boundsInRoot()) }
                .onFocusChanged {
                    if (it.hasFocus) hadFocus = true else if (editing && hadFocus) {
                        // A different field (for example transcript search) now owns focus.
                        // Cancel this edit without clearing that field's focus or keyboard.
                        editing = false
                        hadFocus = false
                    }
                }.focusGroup()) {
            repeat(count) { index ->
                val digits = when {
                    showMillis && index == count - 1 -> 3
                    hasHours && index == 0 -> (duration / 3_600_000).toString().length.coerceAtLeast(2)
                    else -> 2
                }
                val width = with(density) { textMeasurer.measure("0".repeat(digits), style).size.width.toDp() } + 4.dp
                val label = stringResource(labels[index])
                val fieldModifier = Modifier.width(width).heightIn(min = 48.dp).semantics { contentDescription = label }
                if (editing) BasicTextField(values[index], onValueChange = { proposed ->
                    val text = numericPlaybackTimeField(proposed.text, digits)
                    fun cursor(offset: Int) = proposed.text.take(offset).count { it in '0'..'9' }.coerceAtMost(text.length)
                    values = values.toMutableList().also { it[index] = TextFieldValue(text,
                        TextRange(cursor(proposed.selection.start), cursor(proposed.selection.end))) }
                }, singleLine = true, textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = fieldModifier.focusRequester(focus[index]).onFocusChanged { state ->
                        if (state.isFocused) values = values.toMutableList().also {
                            it[index] = it[index].copy(selection = TextRange(0, it[index].text.length))
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false,
                        imeAction = if (index == count - 1) ImeAction.Done else ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focus[(index + 1).coerceAtMost(count - 1)].requestFocus() },
                        onDone = { finish(true) }))
                else Text(displayed[index], style = style, color = MaterialTheme.colorScheme.onSurface,
                    modifier = fieldModifier.clickable(enabled) {
                        values = displayed.map { TextFieldValue(it, selection = TextRange(0, it.length)) }
                        initialField = index; hadFocus = false; editing = true
                    })
                if (index < count - 1) Text(if (showMillis && index == count - 2) "." else ":", style = style)
            }
        }
        if (editing && parsed == null) Text(stringResource(R.string.edit_time_invalid), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
    }
}
