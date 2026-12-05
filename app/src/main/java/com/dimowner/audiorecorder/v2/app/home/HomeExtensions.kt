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

import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.DropDownMenuItem

fun getHomeDroDownMenuItems(flagged: Boolean = false): List<DropDownMenuItem<HomeDropDownMenuItemId>> {
    return HomeDropDownMenuItemId.entries.filterNot { it == HomeDropDownMenuItemId.RESET_AB || it == HomeDropDownMenuItemId.EDIT_AUDIO }.map {
        when (it) {
            HomeDropDownMenuItemId.SETTINGS -> DropDownMenuItem(it, R.string.settings, R.drawable.ic_settings)
            HomeDropDownMenuItemId.IMPORT -> DropDownMenuItem(it, R.string.btn_import, R.drawable.ic_import)
            HomeDropDownMenuItemId.RECOGNIZE -> DropDownMenuItem(it, R.string.transcription_recognize, R.drawable.ic_transcribe)
            HomeDropDownMenuItemId.SKIP_SILENCE -> DropDownMenuItem(it, R.string.player_skip_pauses, R.drawable.ic_skip_next)
            HomeDropDownMenuItemId.EDIT_AUDIO -> DropDownMenuItem(it, R.string.edit_title, R.drawable.ic_pencil)
            HomeDropDownMenuItemId.RESET_AB -> DropDownMenuItem(it, R.string.player_reset_ab, R.drawable.ic_reset_ab)
            HomeDropDownMenuItemId.FLAG_FILE -> DropDownMenuItem(it,
                if (flagged) R.string.file_flag_remove else R.string.file_flag_add,
                if (flagged) R.drawable.ic_flag else R.drawable.ic_flag_outline)
            HomeDropDownMenuItemId.SHARE_FRAGMENT -> DropDownMenuItem(it, R.string.share_fragment, R.drawable.ic_share)
            HomeDropDownMenuItemId.SHARE_TEXT -> DropDownMenuItem(it, R.string.share_selected_text, R.drawable.ic_description)
            HomeDropDownMenuItemId.SHARE -> DropDownMenuItem(
                id = it, textResId = R.string.share, imageResId = R.drawable.ic_share
            )
            HomeDropDownMenuItemId.INFORMATION -> DropDownMenuItem(
                id = it, textResId = R.string.info, imageResId = R.drawable.ic_info
            )
            HomeDropDownMenuItemId.RENAME -> DropDownMenuItem(
                id = it, textResId = R.string.rename, imageResId = R.drawable.ic_pencil
            )
            HomeDropDownMenuItemId.DESCRIPTION -> DropDownMenuItem(
                id = it, textResId = R.string.edit_description, imageResId = R.drawable.ic_description
            )
            HomeDropDownMenuItemId.OPEN_WITH -> DropDownMenuItem(
                id = it, textResId = R.string.open_with, imageResId = R.drawable.ic_open_with
            )
            HomeDropDownMenuItemId.SAVE_AS -> DropDownMenuItem(
                id = it, textResId = R.string.save_as, imageResId = R.drawable.ic_save_alt
            )
            HomeDropDownMenuItemId.DELETE -> DropDownMenuItem(
                id = it, textResId = R.string.delete, imageResId = R.drawable.ic_delete_forever, destructive = true
            )
        }
    }
}
