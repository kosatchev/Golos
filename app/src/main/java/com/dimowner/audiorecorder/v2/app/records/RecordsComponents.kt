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

package com.dimowner.audiorecorder.v2.app.records

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderSpecial
import androidx.compose.material.icons.automirrored.filled.ArrowRight
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.RecordsDropDownMenu
import com.dimowner.audiorecorder.v2.app.records.models.RecordDropDownMenuItemId
import com.dimowner.audiorecorder.v2.app.records.models.SortDropDownMenuItemId

@Composable
fun RecordsTopBar(
    title: String,
    subTitle: String,
    bookmarksSelected: Boolean,
    onBackPressed: () -> Unit,
    onSortItemClick: (SortDropDownMenuItemId) -> Unit,
    onBookmarksClick: (Boolean) -> Unit,
) {
    val expanded = remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .height(64.dp)
            .fillMaxWidth()
            .background(color = MaterialTheme.colorScheme.surface),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start
    ) {
        IconButton(
            onClick = onBackPressed,
            modifier = Modifier
                .padding(8.dp)
                .align(Alignment.CenterVertically),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.navigate_back),
                modifier = Modifier.size(24.dp)
            )
        }

        Column {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 22.sp,
                fontFamily = FontFamily(
                    Font(
                        DeviceFontFamilyName("sans-serif"),
                        weight = FontWeight.Light
                    )
                ),
            )
            Text(
                modifier = Modifier
                    .wrapContentWidth()
                    .wrapContentHeight(),
                text = subTitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 16.sp,
                fontFamily = FontFamily(
                    Font(
                        DeviceFontFamilyName("sans-serif"),
                        weight = FontWeight.Light
                    )
                ),
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        Box {
            RecordsDropDownMenu(
                items = remember { getSortDroDownMenuItems() },
                onItemClick = { itemId ->
                    onSortItemClick(itemId)
                },
                expanded = expanded
            )
            IconButton(
                onClick = {
                    expanded.value = true
                },
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_sort),
                    contentDescription = stringResource(id = R.string.golos_dropdown_menu),
                    modifier = Modifier
                        .size(36.dp)
                        .padding(6.dp)
                )
            }
        }
        IconButton(
            onClick = {
                onBookmarksClick(!bookmarksSelected)
            },
        ) {
            Icon(
                painter = if (bookmarksSelected) {
                    painterResource(id = R.drawable.ic_bookmark)
                } else {
                    painterResource(id = R.drawable.ic_bookmark_bordered)
                },
                contentDescription = stringResource(id = R.string.golos_dropdown_menu),
                modifier = Modifier
                    .size(36.dp)
                    .padding(6.dp)
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
fun RecordsTopBarPreview() {
    RecordsTopBar("Title bar", "By date", false, {}, {}, {})
}

/**
 * The default records list top bar: title, sort subtitle and the Filter, Sort and Search actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScrollableRecordsTopBar(
    title: String,
    subTitle: String,
    filterActiveCount: Int,
    onBackPressed: () -> Unit,
    onFilterClick: () -> Unit,
    onSortItemClick: (SortDropDownMenuItemId) -> Unit,
    onSearchClick: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
    transcriptionCancel: (@Composable () -> Unit)? = null,
    speechSettings: (@Composable () -> Unit)? = null,
) {
    val expanded = remember { mutableStateOf(false) }

    TopAppBar(
        title = {
            Column(
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.Start
            ) {
                Text(
                    modifier = Modifier
                        .wrapContentWidth()
                        .wrapContentHeight(),
                    text = title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 22.sp,
                    fontFamily = FontFamily(
                        Font(
                            DeviceFontFamilyName("sans-serif"),
                            weight = FontWeight.Light
                        )
                    ),
                    fontWeight = FontWeight.Light,
                )
                Text(
                    modifier = Modifier
                        .wrapContentWidth()
                        .wrapContentHeight(),
                    text = subTitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 16.sp,
                    fontFamily = FontFamily(
                        Font(
                            DeviceFontFamilyName("sans-serif"),
                            weight = FontWeight.Light
                        )
                    ),
                    fontWeight = FontWeight.Light,
                )
            }
        },
        navigationIcon = {
            IconButton(
                onClick = onBackPressed,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.navigate_back),
                    modifier = Modifier.size(24.dp)
                )
            }
        },
        actions = {
            BadgedBox(
                badge = {
                    if (filterActiveCount > 0) {
                        Badge { Text(text = filterActiveCount.toString()) }
                    }
                }
            ) {
                IconButton(
                    onClick = onFilterClick,
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_filter),
                        contentDescription = stringResource(id = R.string.filter),
                        modifier = Modifier
                            .size(36.dp)
                            .padding(6.dp)
                    )
                }
            }
            Box {
                RecordsDropDownMenu(
                    items = remember { getSortDroDownMenuItems() },
                    onItemClick = { itemId ->
                        onSortItemClick(itemId)
                    },
                    expanded = expanded
                )
                IconButton(
                    onClick = {
                        expanded.value = true
                    },
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_sort),
                        contentDescription = stringResource(id = R.string.golos_dropdown_menu),
                        modifier = Modifier
                            .size(36.dp)
                            .padding(6.dp)
                    )
                }
            }
            speechSettings?.invoke()
            IconButton(
                onClick = onSearchClick,
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_search),
                    contentDescription = stringResource(id = R.string.search),
                    modifier = Modifier
                        .size(36.dp)
                        .padding(6.dp)
                )
            }
            transcriptionCancel?.invoke()
        },
        scrollBehavior = scrollBehavior,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surface,
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview(showBackground = true)
@Composable
fun ScrollableRecordsTopBarPreview() {
    ScrollableRecordsTopBar(
        "Title bar",
        "By date",
        filterActiveCount = 2,
        onBackPressed = {},
        onFilterClick = {},
        onSortItemClick = {},
        onSearchClick = {},
        scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    )
}

/**
 * Replaces [ScrollableRecordsTopBar] while a search is in progress. The input takes over the
 * whole bar so the query has the full width, gets focus (and the keyboard) as soon as it
 * appears, and every keystroke is reported through [onQueryChange]. The trailing button clears
 * a non-empty query, and the navigation icon leaves search mode.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordsSearchTopBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onCloseSearch: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    TopAppBar(
        title = {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
                placeholder = {
                    Text(
                        text = stringResource(id = R.string.search_records_hint),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 20.sp,
                        fontFamily = FontFamily(
                            Font(
                                DeviceFontFamilyName("sans-serif"),
                                weight = FontWeight.Light
                            )
                        ),
                        fontWeight = FontWeight.Light,
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.titleLarge,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        },
        navigationIcon = {
            IconButton(onClick = onCloseSearch) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.search_close),
                    modifier = Modifier.size(24.dp)
                )
            }
        },
        actions = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.search_clear),
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surface,
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview(showBackground = true)
@Composable
fun RecordsSearchTopBarPreview() {
    RecordsSearchTopBar(
        query = "meeting notes",
        onQueryChange = {},
        onCloseSearch = {},
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview(showBackground = true)
@Composable
fun RecordsSearchTopBarEmptyPreview() {
    RecordsSearchTopBar(
        query = "",
        onQueryChange = {},
        onCloseSearch = {},
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultiSelectTopBar(
    selectedItemsCount: Int,
    onCancelClick: () -> Unit,
    onShareClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onDeleteClick: () -> Unit,
    moveToFolder: Boolean = false,
    fileActionEnabled: Boolean = true,
) {
    TopAppBar(
        title = {
            Text(
                text = stringResource(R.string.items_selected, selectedItemsCount),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 22.sp,
                fontFamily = FontFamily(
                    Font(
                        DeviceFontFamilyName("sans-serif"),
                        weight = FontWeight.Light
                    )
                ),
                fontWeight = FontWeight.Light,
            )
        },
        navigationIcon = {
            IconButton(
                onClick = onCancelClick,
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.btn_cancel),
                    modifier = Modifier.size(24.dp)
                )
            }
        },
        actions = {
            IconButton(
                onClick = onShareClick,
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_share),
                    contentDescription = stringResource(id = R.string.share),
                    modifier = Modifier
                        .size(36.dp)
                        .padding(6.dp)
                )
            }
            IconButton(
                onClick = onDownloadClick,
                enabled = fileActionEnabled,
            ) {
                Icon(
                    painter = painterResource(id = if (moveToFolder) R.drawable.ic_drive_file_move else R.drawable.ic_save_alt),
                    contentDescription = stringResource(id = if (moveToFolder) R.string.library_move else R.string.save_as),
                    modifier = Modifier
                        .size(36.dp)
                        .padding(6.dp)
                )
            }
            IconButton(
                onClick = onDeleteClick,
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_delete),
                    contentDescription = stringResource(id = R.string.delete),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .size(36.dp)
                        .padding(6.dp)
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surface,
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview(showBackground = true)
@Composable
fun MultiSelectTopBarPreview() {
    MultiSelectTopBar(3, {}, {}, {}, {})
}


@Composable
fun RecordingCategoryView(
    name: String, depth: Int, expanded: Boolean, onClick: () -> Unit,
    onDelete: (() -> Unit)? = null, onRecordHere: (() -> Unit)? = null,
    isRecordingFolder: Boolean = false,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick,
            onLongClick = { menuExpanded = onDelete != null || onRecordHere != null })
            .padding(start = (12 + depth.coerceAtMost(8) * 12).dp, end = 8.dp)
            .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (expanded) Icons.Default.ExpandMore else Icons.AutoMirrored.Filled.ArrowRight,
                contentDescription = stringResource(R.string.library_expand))
            Icon(if (isRecordingFolder) Icons.Default.FolderSpecial else Icons.Default.Folder,
                contentDescription = if (isRecordingFolder) stringResource(R.string.library_recording_folder) else null,
                tint = if (isRecordingFolder) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp))
            Text(name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            if (onDelete != null || onRecordHere != null) Box {
                IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.golos_dropdown_menu))
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    if (onRecordHere != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.library_record_here)) },
                        onClick = { menuExpanded = false; onRecordHere() })
                    if (onDelete != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.library_delete_empty_folder)) },
                        onClick = { menuExpanded = false; onDelete() })
                }
            }
        }
    }
}

@Composable
fun RecordListItemView(
    name: String,
    details: String,
    duration: String,
    description: String,
    isBookmarked: Boolean,
    isSelected: Boolean,
    isShowMenuButton: Boolean,
    onClickItem: () -> Unit,
    onLongClickItem: () -> Unit,
    onClickBookmark: (Boolean) -> Unit,
    onClickMenu: (RecordDropDownMenuItemId) -> Unit,
    onClickDescription: () -> Unit,
    modifier: Modifier = Modifier,
    onClickPlay: () -> Unit = {},
    onClickStop: () -> Unit = {},
    showStop: Boolean = false,
    playbackEnabled: Boolean = true,
    canMoveToFolder: Boolean = false,
    canSaveAs: Boolean = true,
    canDeleteText: Boolean = false,
    transcriptionAction: (@Composable () -> Unit)? = null,
    transcriptionProgress: Float? = null,
    transcriptionPreparing: Boolean = false,
) {
    val expanded = remember { mutableStateOf(false) }

    Column(
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .background(
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                    } else {
                        Color.Transparent
                    }
                )
                .combinedClickable(
                    onClick = { onClickItem() },
                    onLongClick = { onLongClickItem() }
                )
                .fillMaxWidth()
                .padding(start = 16.dp, end = 0.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Name + duration/details
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = name,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 19.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .wrapContentHeight(),
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = duration,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = details,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 13.sp,
                        fontFamily = FontFamily(
                            Font(
                                DeviceFontFamilyName("sans-serif"),
                                weight = FontWeight.Light,
                            )
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(),
                    )
                }
                // Optional description/note line. Tapping it opens the edit dialog.
                // View is hidden when description is empty.
                Spacer(modifier = Modifier.height(2.dp))
                if (description.isNotBlank()) {
                    Text(
                        text = description,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .wrapContentWidth()
                            .clickable(onClick = onClickDescription)
                            .padding(vertical = 2.dp),
                    )
                }
            }

            transcriptionAction?.invoke()
            IconButton(
                onClick = if (showStop) onClickStop else onClickPlay,
                enabled = playbackEnabled,
                modifier = Modifier.size(width = 40.dp, height = 42.dp),
            ) {
                Icon(painterResource(if (showStop) R.drawable.ic_stop else R.drawable.ic_play),
                    contentDescription = stringResource(
                        if (showStop) R.string.library_record_stop else R.string.library_record_play, name),
                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            }

            // Bookmark button
            IconButton(
                onClick = { onClickBookmark(!isBookmarked) },
                modifier = Modifier.size(width = 36.dp, height = 42.dp),
            ) {
                Icon(
                    painter = if (isBookmarked) {
                        painterResource(id = R.drawable.ic_bookmark_small)
                    } else {
                        painterResource(id = R.drawable.ic_bookmark_bordered_small)
                    },
                    contentDescription = stringResource(id = R.string.bookmarks),
                    tint = if (isBookmarked) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(20.dp),
                )
            }

            // More menu button
            if (isShowMenuButton) {
                Box(modifier = Modifier.align(Alignment.CenterVertically)) {
                    RecordsDropDownMenu(
                        items = remember(canMoveToFolder, canSaveAs, canDeleteText) {
                            getRecordsDroDownMenuItems().filter {
                                (it.id != RecordDropDownMenuItemId.MOVE_TO_FOLDER || canMoveToFolder) &&
                                    (it.id != RecordDropDownMenuItemId.SAVE_AS || canSaveAs) &&
                                    (it.id != RecordDropDownMenuItemId.DELETE_TEXT || canDeleteText)
                            }
                        },
                        onItemClick = { itemId -> onClickMenu(itemId) },
                        expanded = expanded,
                    )
                    IconButton(
                        onClick = { expanded.value = !expanded.value },
                        modifier = Modifier.size(width = 36.dp, height = 42.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(id = R.string.golos_dropdown_menu),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.width(40.dp))
            }
        }
        if (transcriptionProgress != null) {
            if (transcriptionPreparing) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            else LinearProgressIndicator(progress = { transcriptionProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(2.dp))
        }
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
        )
    }
}

@Preview(showBackground = true)
@Composable
fun RecordListItemPreview() {
    RecordListItemView(
        name = "Recording_2024-01-15",
        details = "1.5 MB · mp4 · 192 kbps · 48 kHz",
        duration = "3:15",
        description = "Meeting notes: discuss Q3 roadmap and budget planning for the next sprint.",
        isBookmarked = true,
        isSelected = false,
        isShowMenuButton = true,
        onClickItem = {},
        onLongClickItem = {},
        onClickBookmark = {},
        onClickMenu = {},
        onClickDescription = {},
    )
}

@Preview(showBackground = true)
@Composable
fun RecordListItemSelectedPreview() {
    RecordListItemView(
        name = "Recording_2024-01-15",
        details = "4.5 MB · mp3 · 128 kbps · 32 kHz",
        duration = "8:15",
        description = "",
        isBookmarked = false,
        isSelected = true,
        isShowMenuButton = false,
        onClickItem = {},
        onLongClickItem = {},
        onClickBookmark = {},
        onClickMenu = {},
        onClickDescription = {},
    )
}

@Composable
fun MultiSelectMenu(
    selectedItemsCount: Int,
    onCancelClick: () -> Unit,
    onShareClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .height(64.dp)
            .fillMaxWidth()
            .background(color = MaterialTheme.colorScheme.surface),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start
    ) {
        IconButton(
            onClick = onCancelClick,
            modifier = Modifier
                .padding(8.dp)
                .align(Alignment.CenterVertically),
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = stringResource(R.string.btn_cancel),
                modifier = Modifier.size(24.dp)
            )
        }

        Text(
            text = stringResource(R.string.items_selected, selectedItemsCount),
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 22.sp,
            fontFamily = FontFamily(
                Font(
                    DeviceFontFamilyName("sans-serif"),
                    weight = FontWeight.Light
                )
            ),
        )

        Spacer(modifier = Modifier.weight(1f))

        IconButton(
            onClick = onShareClick,
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_share),
                contentDescription = stringResource(id = R.string.share),
                modifier = Modifier
                    .size(36.dp)
                    .padding(6.dp)
            )
        }
        IconButton(
            onClick = onDownloadClick,
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_save_alt),
                contentDescription = stringResource(id = R.string.save_as),
                modifier = Modifier
                    .size(36.dp)
                    .padding(6.dp)
            )
        }
        IconButton(
            onClick = onDeleteClick,
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_delete),
                contentDescription = stringResource(id = R.string.delete),
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .size(36.dp)
                    .padding(6.dp)
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
fun MultiSelectMenuPreview() {
    MultiSelectMenu(3, {},{}, {}, {})
}
