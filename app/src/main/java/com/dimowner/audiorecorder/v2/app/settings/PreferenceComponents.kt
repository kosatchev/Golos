package com.dimowner.audiorecorder.v2.app.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.components.DISABLED_ALPHA

data class PreferenceOption<T>(val value: T, val label: String, val description: String? = null)

internal enum class PreferenceDestination { PAGE, EXTERNAL }

@Composable internal fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary)
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable internal fun PreferenceRow(title: String, modifier: Modifier = Modifier, value: String? = null, @DrawableRes icon: Int? = null,
    enabled: Boolean = true, onClick: (() -> Unit)? = null,
    onInfo: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null,
    destination: PreferenceDestination? = null) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).alpha(if (enabled) 1f else DISABLED_ALPHA)
        .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
        .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!value.isNullOrBlank()) Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onInfo != null) IconButton(onClick = onInfo, enabled = enabled) {
            Icon(Icons.Default.Info, stringResource(R.string.info), Modifier.size(20.dp))
        }
        if (trailing != null) trailing() else if (onClick != null && destination != null) Icon(
            if (destination == PreferenceDestination.EXTERNAL) Icons.AutoMirrored.Filled.OpenInNew
            else Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
            Modifier.padding(end = 8.dp).size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable internal fun PreferenceSwitch(title: String, checked: Boolean, @DrawableRes icon: Int,
    enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    PreferenceRow(title, icon = icon, enabled = enabled,
        modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        trailing = { Switch(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(end = 8.dp)) })
}

@Composable internal fun <T> PreferenceChoice(title: String, selected: T?, options: List<PreferenceOption<T>>,
    @DrawableRes icon: Int? = null, enabled: Boolean = true, onInfo: (() -> Unit)? = null, onSelect: (T) -> Unit,
    footer: (@Composable () -> Unit)? = null, summary: String? = null) {
    if (options.size <= 1) {
        PreferenceRow(title, value = summary ?: options.firstOrNull()?.label ?: stringResource(R.string.empty),
            icon = icon, enabled = enabled, onInfo = onInfo)
        return
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    PreferenceRow(title, value = summary ?: options.firstOrNull { it.value == selected }?.label ?: stringResource(R.string.empty),
        icon = icon, enabled = enabled, onClick = { expanded = true }, onInfo = onInfo)
    if (expanded) AlertDialog(onDismissRequest = { expanded = false }, title = { Text(title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
            for (option in options) Row(Modifier.fillMaxWidth().selectable(selected == option.value, enabled = enabled,
                role = Role.RadioButton, onClick = { expanded = false; onSelect(option.value) })
                .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RadioButton(selected == option.value, onClick = null, enabled = enabled)
                Column(Modifier.weight(1f)) {
                    Text(option.label, style = MaterialTheme.typography.bodyLarge)
                    option.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            footer?.invoke()
        } }, confirmButton = { TextButton(onClick = { expanded = false }) { Text(stringResource(R.string.btn_cancel)) } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun <T> PreferenceSegments(title: String, selected: T?, options: List<PreferenceOption<T>>,
    enabled: Boolean = true, onInfo: (() -> Unit)? = null, onSelect: (T) -> Unit) {
    if (options.size <= 1) {
        PreferenceRow(title, value = options.firstOrNull()?.label, enabled = enabled, onInfo = onInfo)
        return
    }
    Column(Modifier.fillMaxWidth().alpha(if (enabled) 1f else DISABLED_ALPHA)) {
        PreferenceRow(title, enabled = enabled, onInfo = onInfo)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            options.forEachIndexed { index, option ->
                SegmentedButton(selected = selected == option.value, onClick = { onSelect(option.value) }, enabled = enabled,
                    shape = SegmentedButtonDefaults.itemShape(index, options.size)) {
                    Text(option.label, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
