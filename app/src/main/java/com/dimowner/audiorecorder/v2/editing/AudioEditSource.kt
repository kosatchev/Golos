package com.dimowner.audiorecorder.v2.editing

import android.os.Parcelable
import com.dimowner.audiorecorder.v2.data.RecordFailure
import com.dimowner.audiorecorder.v2.data.RecordOperationRejected
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import kotlinx.parcelize.Parcelize

/** Identity of the audio used to build the editor draft, independent of its current location. */
@Parcelize
data class AudioEditSource(val recordId: Long, val sha256: String, val added: Long, val duration: Long) : Parcelable {
    init {
        require(recordId >= 0 && duration > 0 && sha256.matches(Regex("[0-9a-f]{64}")))
    }

    internal fun checkRecord(record: RecordEntity) {
        if (record.id != recordId || record.added != added || record.duration != duration)
            throw RecordOperationRejected(RecordFailure.SOURCE_CHANGED)
    }

    internal fun checkHash(hash: String) {
        if (hash != sha256) throw RecordOperationRejected(RecordFailure.SOURCE_CHANGED)
    }
}
