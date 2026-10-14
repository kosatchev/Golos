package com.dimowner.audiorecorder.v2.library

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.dimowner.audiorecorder.v2.data.room.RecordEntity

/** A durable transfer journal, separate from the audio record and its user metadata. */
@Entity(
    tableName = "library_entries",
    foreignKeys = [ForeignKey(
        entity = RecordEntity::class, parentColumns = ["id"], childColumns = ["recordId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class LibraryEntry(
    @PrimaryKey val recordId: Long,
    val rootUri: String,
    val folderUri: String,
    val folderPath: String,
    val sourcePath: String = "",
    val documentUri: String = "",
    val targetName: String = "",
    val sha256: String = "",
    val state: String = WAITING,
    val error: String = "",
    val available: Boolean = true,
    val modified: Long = 0,
) {
    companion object {
        const val WAITING = "waiting"
        const val COPYING = "copying"
        const val READY = "ready"
    }
}

@Dao
interface LibraryDao {
    @Query("SELECT * FROM library_entries") fun all(): List<LibraryEntry>
    @Query("SELECT * FROM library_entries WHERE recordId = :id") fun get(id: Long): LibraryEntry?
    @Upsert fun save(entry: LibraryEntry)
    @Query("DELETE FROM library_entries WHERE recordId = :id") fun delete(id: Long)
}

data class LibraryFolder(val rootUri: String, val uri: String, val path: String, val depth: Int)

data class LibrarySnapshot(
    val externalMode: Boolean = false,
    val rootUri: String = "",
    val recordingFolder: String = "",
    val folders: List<LibraryFolder> = emptyList(),
    val entries: Map<Long, LibraryEntry> = emptyMap(),
    val busy: Boolean = false,
    val message: String = "",
    val revision: Long = 0,
)
