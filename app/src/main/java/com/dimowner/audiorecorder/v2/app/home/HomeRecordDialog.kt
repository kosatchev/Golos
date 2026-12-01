package com.dimowner.audiorecorder.v2.app.home

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

internal enum class HomeRecordOperation { DELETE, RENAME, EXPORT }

/** The confirmation belongs to the displayed record, including after an import or recreation. */
@Parcelize
internal data class HomeRecordDialog(
    val recordId: Long,
    val recordName: String,
    val operation: HomeRecordOperation,
) : Parcelable
