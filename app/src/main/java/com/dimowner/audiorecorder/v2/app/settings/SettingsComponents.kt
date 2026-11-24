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

package com.dimowner.audiorecorder.v2.app.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.InfoAlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton

@Composable
fun SettingsItem(
    label: String,
    iconRes: Int,
    onClick: () -> Unit,
) {
    PreferenceRow(label, icon = iconRes, onClick = onClick)
}

@Composable
fun SettingsItemText(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
}

@Preview(showBackground = true)
@Composable
fun SettingsItemPreview() {
    SettingsItem("Label", R.drawable.ic_color_lens, {})
}

@Composable
fun SettingsItemCheckBox(
    checked: Boolean,
    label: String,
    iconRes: Int,
    onCheckedChange: ((Boolean) -> Unit),
    enabled: Boolean = true,
) {
    PreferenceSwitch(label, checked, iconRes, enabled, onCheckedChange)
}

@Preview(showBackground = true)
@Composable
fun SettingsItemCheckBoxPreview() {
    SettingsItemCheckBox(true,"Label", R.drawable.ic_color_lens, {})
}

@Composable
fun AppInfoView(appName: String, version: String, onClick: () -> Unit = {}) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(16.dp),
    ) {
        Text(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight(),
            textAlign = TextAlign.Center,
            text = appName,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 20.sp,
            fontFamily = FontFamily(
                Font(
                    DeviceFontFamilyName("sans-serif"),
                    weight = FontWeight.Medium
                )
            ),
        )
        Text(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight(),
            textAlign = TextAlign.Center,
            text = version,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 18.sp,
            fontWeight = FontWeight.Light
        )
    }
}

@Preview(showBackground = true)
@Composable
fun AppInfoViewPreview() {
    AppInfoView("App Name", "App Version")
}

@Composable
fun InfoTextView(value: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 0.dp, 16.dp, 0.dp),
    ) {
        Text(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight(),
            text = value,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 18.sp,
            fontWeight = FontWeight.Light
        )
    }
}

@Preview(showBackground = true)
@Composable
fun InfoTextViewPreview() {
    InfoTextView("InfoTextView")
}

@Composable
fun DropDownSetting(
    items: List<NameFormatItem>,
    selectedItem: NameFormatItem?,
    onSelect: (NameFormatItem) -> Unit,
    onEditNameFormat: (() -> Unit)? = null,
    format: com.dimowner.audiorecorder.v2.data.model.RecordingFormat = com.dimowner.audiorecorder.v2.data.model.RecordingFormat.M4a,
) {
    PreferenceChoice(stringResource(R.string.record_name_format), selectedItem?.nameFormat,
        items.map { PreferenceOption(it.nameFormat, stringResource(when (it.nameFormat) {
            com.dimowner.audiorecorder.v2.data.model.NameFormat.Record -> R.string.settings_name_count
            com.dimowner.audiorecorder.v2.data.model.NameFormat.Date -> R.string.settings_name_date
            com.dimowner.audiorecorder.v2.data.model.NameFormat.DateUs -> R.string.settings_name_us
            com.dimowner.audiorecorder.v2.data.model.NameFormat.DateIso8601 -> R.string.settings_name_iso
            com.dimowner.audiorecorder.v2.data.model.NameFormat.DateLong -> R.string.settings_name_long
            com.dimowner.audiorecorder.v2.data.model.NameFormat.Timestamp -> R.string.settings_name_timestamp
            com.dimowner.audiorecorder.v2.data.model.NameFormat.Custom -> R.string.settings_name_custom
        }), nameExampleForFormat(it.nameText, format)) }, icon = R.drawable.ic_title,
        onSelect = { value -> items.firstOrNull { it.nameFormat == value }?.let(onSelect) },
        summary = selectedItem?.let { nameExampleForFormat(it.nameText, format) })
    if (onEditNameFormat != null) PreferenceRow(stringResource(R.string.name_format_edit),
        icon = R.drawable.ic_pencil, onClick = onEditNameFormat)
}

@Composable
fun SettingsInfoDialog(openDialog: MutableState<Boolean>, message: String) {
    if (openDialog.value) {
        InfoAlertDialog(
            onDismissRequest = { openDialog.value = false },
            onConfirmation = {
                openDialog.value = false
            },
            dialogTitle = stringResource(id = R.string.info),
            dialogText = buildAnnotatedString {
                append(message)
            },
            icon = Icons.Default.Info,
            dismissButton = stringResource(id = R.string.btn_ok)
        )
    }
}

@Composable
fun SettingsInfoDialog(
    openDialog: MutableState<Boolean>,
    message: AnnotatedString,
    title: String = stringResource(id = R.string.info)
) {
    if (openDialog.value) {
        InfoAlertDialog(
            onDismissRequest = { openDialog.value = false },
            onConfirmation = {
                openDialog.value = false
            },
            dialogTitle = title,
            dialogText = message,
            icon = Icons.Default.Info,
            dismissButton = stringResource(id = R.string.btn_got_it)
        )
    }
}

@Preview(showBackground = true)
@Composable
fun SettingsInfoDialogPreview() {
    SettingsInfoDialog(
        remember {mutableStateOf(true) },
        buildAnnotatedString {
            append("Information massage")
        }
    )
}

@Composable
fun SettingsWarningDialog(openDialog: MutableState<Boolean>, message: String) {
    if (openDialog.value) {
        InfoAlertDialog(
            onDismissRequest = { openDialog.value = false },
            onConfirmation = {
                openDialog.value = false
            },
            dialogTitle = stringResource(id = R.string.warning),
            dialogText = buildAnnotatedString {
                append(message)
            },
            icon = Icons.Default.Warning,
            dismissButton = stringResource(id = R.string.btn_ok)
        )
    }
}

@Preview(showBackground = true)
@Composable
fun SettingsWarningDialogPreview() {
    SettingsWarningDialog(remember {mutableStateOf(true) }, "Warning message")
}

@Composable
fun AuthorNameSettingItem(
    currentAuthorName: String,
    onClick: () -> Unit,
    onClickInfo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PreferenceRow(stringResource(R.string.records_author_name), value = currentAuthorName.ifBlank { stringResource(R.string.settings_not_set) },
        icon = R.drawable.ic_artist, modifier = modifier, onClick = onClick, onInfo = onClickInfo)
}

@Composable
fun AuthorNameEditDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by androidx.compose.runtime.saveable.rememberSaveable(currentName) { mutableStateOf(currentName) }
    androidx.compose.material3.AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.records_author_name)) },
        text = { OutlinedTextField(text, { text = it }, singleLine = true,
            label = { Text(stringResource(R.string.records_author_name_hint)) }) },
        confirmButton = { TextButton(onClick = { onConfirm(text) }) { Text(stringResource(R.string.btn_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.btn_cancel)) } })
}

@Composable
fun LegacyAppSwitchPanel(
    onSwitch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .wrapContentHeight()
            .padding(4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .size(28.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
            ) {
                Text(
                    text = stringResource(R.string.legacy_app),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = stringResource(R.string.legacy_app_subtitle),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Light,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        OutlinedButton(
            onClick = onSwitch,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 8.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.6f)),
        ) {
            Text(
                text = stringResource(R.string.switch_to_legacy),
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
fun LegacyAppSwitchPanelPreview() {
    LegacyAppSwitchPanel(onSwitch = {})
}
