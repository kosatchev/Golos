package com.dimowner.audiorecorder.v2.app

import android.content.Context
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.data.RecordFailure
import com.dimowner.audiorecorder.v2.data.RecordResult

fun RecordResult<*>.errorMessage(context: Context): String = context.getString(when ((this as? RecordResult.Failure)?.reason) {
    RecordFailure.SOURCE_CHANGED -> R.string.operation_source_changed
    RecordFailure.BUSY -> R.string.operation_busy
    RecordFailure.NOT_FOUND -> R.string.operation_not_found
    RecordFailure.NAME_CONFLICT -> R.string.error_file_exists
    RecordFailure.NO_SPACE -> R.string.msg_not_enough_storage_space
    RecordFailure.PERMISSION -> R.string.error_permission_denied
    else -> R.string.library_error
})
