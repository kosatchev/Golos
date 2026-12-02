package com.dimowner.audiorecorder.v2.app.records

import android.os.Bundle
import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilter
import com.dimowner.audiorecorder.v2.data.model.SortOrder

data class RecordsQuery(val sortOrder: SortOrder = SortOrder.DateDesc,
    val filter: RecordsFilter = RecordsFilter(), val search: String = "", val searchInTranscripts: Boolean = false) {
    fun toBundle() = Bundle().apply {
        putBoolean("transcripts", searchInTranscripts); putString("sort", sortOrder.name); putString("search", search)
        putBoolean("bookmarked", filter.bookmarkedOnly)
        putString("folder", filter.folderUri); putBoolean("pending", filter.pendingOnly)
        putStringArrayList("formats", ArrayList(filter.formats))
        putIntArray("rates", filter.sampleRates.toIntArray())
        putIntArray("channels", filter.channelCounts.toIntArray())
        putIntArray("bitrates", filter.bitrates.toIntArray())
    }
    companion object {
        fun fromBundle(bundle: Bundle?): RecordsQuery {
            if (bundle == null) return RecordsQuery()
            return RecordsQuery(runCatching { SortOrder.valueOf(bundle.getString("sort").orEmpty()) }.getOrDefault(SortOrder.DateDesc),
                RecordsFilter(bookmarkedOnly = bundle.getBoolean("bookmarked"),
                    folderUri = bundle.getString("folder"), pendingOnly = bundle.getBoolean("pending"),
                    formats = bundle.getStringArrayList("formats").orEmpty().toSet(),
                    sampleRates = bundle.getIntArray("rates")?.toSet().orEmpty(),
                    channelCounts = bundle.getIntArray("channels")?.toSet().orEmpty(),
                    bitrates = bundle.getIntArray("bitrates")?.toSet().orEmpty()), bundle.getString("search").orEmpty(), bundle.getBoolean("transcripts"))
        }
    }
}

data class RecordSelection(val records: List<RecordListItem> = emptyList()) {
    val ids get() = records.map { it.recordId }
    fun toggle(record: RecordListItem): RecordSelection = if (records.any { it.recordId == record.recordId })
        copy(records = records.filterNot { it.recordId == record.recordId }) else copy(records = records + record)
}
