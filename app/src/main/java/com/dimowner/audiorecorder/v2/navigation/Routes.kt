package com.dimowner.audiorecorder.v2.navigation

object Routes {

    const val HOME_SCREEN = "HOME_SCREEN"
    const val AUDIO_EDITOR_SCREEN = "AUDIO_EDITOR_SCREEN"
    const val RECORDS_SCREEN = "RECORDS_SCREEN"
    const val SETTINGS_SCREEN = "SETTINGS_SCREEN"
    const val RECORD_INFO_SCREEN = "RECORD_INFO_SCREEN"
    const val DELETED_RECORDS_SCREEN = "DELETED_RECORDS_SCREEN"
    const val LOST_RECORDS_SCREEN = "LOST_RECORDS_SCREEN"
    const val WELCOME_SCREEN = "WELCOME_SCREEN"
    const val WELCOME_SETUP_SETTINGS_SCREEN = "WELCOME_SETUP_SETTINGS_SCREEN"
    const val NAME_FORMAT_CONSTRUCTOR_SCREEN = "NAME_FORMAT_CONSTRUCTOR_SCREEN"

    const val RECORD_ID = "recordId"
    fun info(id: Long): String { require(id >= 0); return "$RECORD_INFO_SCREEN/$id" }
    fun editor(session: com.dimowner.audiorecorder.v2.app.editor.PlayerEditorSession): String =
        "$AUDIO_EDITOR_SCREEN?path=${android.net.Uri.encode(session.path)}&position=${session.position}&recordId=${session.recordId}"
    fun lost(ids: List<Long>): String {
        require(ids.isNotEmpty() && ids.all { it >= 0 })
        return "$LOST_RECORDS_SCREEN/${ids.distinct().joinToString(",")}"
    }
    const val LOST_RECORD_IDS = "lost_record_ids"
}
