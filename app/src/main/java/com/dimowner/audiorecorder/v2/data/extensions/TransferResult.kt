package com.dimowner.audiorecorder.v2.data.extensions

import android.content.Context
import com.dimowner.audiorecorder.R

fun Context.formatTransferResult(copied: Int, failed: Int, moving: Boolean = false): String {
    val success = if (moving) R.plurals.move_records_success_count else R.plurals.downloading_success_count
    val failure = if (moving) R.plurals.move_records_failed_count else R.plurals.downloading_failed_count
    return getString(R.string.transfer_result_summary,
        resources.getQuantityString(success, copied, copied),
        resources.getQuantityString(failure, failed, failed))
}
