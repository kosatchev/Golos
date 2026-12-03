package com.dimowner.audiorecorder.v2.transcription

import android.app.Application
import androidx.room.Room
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.dimowner.audiorecorder.v2.app.records.RecordsQuery
import com.dimowner.audiorecorder.v2.app.records.RecordsViewModel
import com.dimowner.audiorecorder.v2.app.records.RecordsScreenAction
import com.dimowner.audiorecorder.v2.audio.PlaybackController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.app.records.models.RecordsFilter
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.RecordsDataSourceImpl
import com.dimowner.audiorecorder.v2.data.model.SortOrder
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Real Room coverage for shared library, reader and folder-queue search semantics. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LibraryTranscriptSearchTest {
    private lateinit var db: AppDatabase
    private lateinit var source: RecordsDataSourceImpl
    private lateinit var prefs: PrefsV2
    @Before fun setup() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        prefs = mockk<PrefsV2>(relaxed = true)
        every { prefs.recordedRecordId } returns -1
        every { prefs.activeRecordId } returns -1
        source = RecordsDataSourceImpl(prefs, db.recordDao(), mockk(relaxed = true), mockk(relaxed = true), LibraryRepository(app, db, prefs))
        source.transcriptSearch = LibraryTranscriptSearch(db)
    }
    @After fun close() { db.close() }
    private fun document(text: String, name: String = "Synthetic search fixture"): Long {
        val id = db.recordDao().insertRecord(RecordEntity(name = name, duration = 1000,
            created = 1, added = 1, removed = Long.MAX_VALUE, path = "content://search-test-owned/${name.hashCode()}.wav",
            format = "wav", size = 100, sampleRate = 16000, channelCount = 1, bitrate = 0,
            isBookmarked = false, isWaveformProcessed = false, isMovedToRecycle = false, amps = intArrayOf(), description = ""))
        db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = text))
        return id
    }
    private fun assertGlobalMatchesInline(text: String, query: String) = runBlocking {
        val id = document(text)
        assertEquals("The shared inline matcher must find the reference match", 1, source.transcriptMatches(id, query).size)
        val found = source.getRecords(1, 50, SortOrder.DateDesc, RecordsFilter(), query, true).map { it.id }
        assertEquals("Global transcript search must retain an inline match: '$query' in '$text'", listOf(id), found)
    }
    @Test fun folderQueueMustFollowTheVisibleTranscriptSearchResults() = runTest {
        val wanted = document("привет мир", name = "Phrase match")
        val other = document("мир привет", name = "Words in a different order")
        val folder = "content://search-test-owned/folder"
        for (id in listOf(wanted, other)) db.openHelper.writableDatabase.execSQL(
            "INSERT INTO library_entries (recordId, rootUri, folderUri, folderPath, sourcePath, documentUri, targetName, sha256, state, error, available, modified) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any>(id, "content://search-test-owned/root", folder, "/Search test", "", "", "", "", "ready", "", 1, 0))
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val player = PlaybackController(mockk(relaxed = true))
        val saved = SavedStateHandle(mapOf(
            "records.query" to RecordsQuery(search = "привет мир", searchInTranscripts = true).toBundle(),
            "records.searchOpen" to true, "records.transcriptScope" to true))
        val vm = RecordsViewModel(source, prefs, player, mockk(relaxed = true), mockk(relaxed = true),
            dispatcher, dispatcher, ApplicationProvider.getApplicationContext<Application>(), savedStateHandle = saved)
        try {
            vm.onStart(false)
            runCurrent()
            assertEquals("Visible results provide the reference order", listOf(wanted), vm.state.value.recordsMap.values.flatten().map { it.recordId })
            vm.onAction(RecordsScreenAction.PlayFolder(folder))
            runCurrent()
            assertEquals("Play all must contain exactly the displayed phrase matches", listOf(wanted), player.queue.value.items.map { it.id })
        } finally {
            vm.viewModelScope.cancel()
            player.release()
            Dispatchers.resetMain()
        }
    }
    @Test fun ordinaryWholeWordProvidesAControl() = assertGlobalMatchesInline("Привет, мир!", "привет")
    @Test fun globalSearchFindsFragmentsInsideWords() = assertGlobalMatchesInline("банан", "ан")
    @Test fun globalSearchFoldsRussianYo() = assertGlobalMatchesInline("Ёлка", "елка")
    @Test fun globalSearchFoldsRussianYoInTheQuery() = assertGlobalMatchesInline("елка", "ёлка")
    @Test fun paginationFollowsExactMatchesAndFilters() = runBlocking {
        document("мир привет", "A wrong order")
        val first = document("привет мир", "B first match")
        val second = document("привет, мир!", "C second match")
        document("привет мир", "D excluded by format")
        db.openHelper.writableDatabase.execSQL("UPDATE records SET format = 'mp3' WHERE name LIKE 'D %'")
        val filter = RecordsFilter(formats = setOf("wav"))
        assertEquals(listOf(first), source.getRecords(1, 1, SortOrder.NameAsc, filter, "привет мир", true).map { it.id })
        assertEquals(listOf(second), source.getRecords(2, 1, SortOrder.NameAsc, filter, "привет мир", true).map { it.id })
        assertTrue(source.getRecords(3, 1, SortOrder.NameAsc, filter, "привет мир", true).isEmpty())
    }
    @Test fun canonicallyEquivalentTextAndPunctuationMatchTheReader() =
        assertGlobalMatchesInline("Cafe\u0301, déjà-vu!", "CAFÉ déjà vu")

    @Test fun unpagedSearchExceedsSqliteBindLimitWithoutLoadingWaveforms() = runBlocking {
        val ids = mutableListOf<Long>()
        db.runInTransaction {
            repeat(1005) { index -> ids += document("A matching transcript", index.toString().padStart(4, '0')) }
            db.openHelper.writableDatabase.execSQL("UPDATE records SET amps = '1,2,3'")
        }
        val records = source.getRecords(1, Int.MAX_VALUE, SortOrder.NameAsc, RecordsFilter(), "matching", true)
        assertEquals(ids, records.map { it.id })
        assertTrue(records.all { it.amps.isEmpty() })
    }
    @Test fun searchReadsTextLargerThanCursorWindowWithMultibyteAndNulContent() = runBlocking {
        val id = document("я".repeat(1_100_000) + "\u0000 Искомый хвост")
        assertEquals(listOf(id), source.getRecords(1, 10, SortOrder.NameAsc, RecordsFilter(), "искомый хвост", true).map { it.id })
    }
    @Test fun recordingNameSearchIgnoresCyrillicCase() = runBlocking {
        val id = document("Текст", name = "Собрание")
        assertEquals(listOf(id), source.getRecords(1, 50, SortOrder.DateDesc, RecordsFilter(), "собрание", false).map { it.id })
    }
    @Test fun recordingNameSearchHasAnAsciiControl() = runBlocking {
        val id = document("Текст", name = "Meeting")
        assertEquals(listOf(id), source.getRecords(1, 50, SortOrder.DateDesc, RecordsFilter(), "meeting", false).map { it.id })
    }
    private fun timedDocument(text: String, labels: List<String>): Long {
        val id = document(text)
        val doc = TimedTranscript(text = text, sourceHash = "a".repeat(64), durationMs = 10000,
            engineId = "test", completedSamples = 160000,
            tokens = labels.mapIndexed { i, label -> SpeechToken(i, "▁" + label, i * 1000L + 100, i * 1000L + 400) })
        db.runInTransaction {
            db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = text,
                sourceHash = doc.sourceHash, audioDurationMs = doc.durationMs, engineId = doc.engineId,
                completedSamples = doc.completedSamples))
            db.transcriptDao().insertTokens(doc.tokens.rows(id))
        }
        return id
    }
    @Test fun plainWordGroupingMapsTheLastHitByCharacterPositionInsteadOfOrdinal() {
        val id = timedDocument("кот-кот дом кот", listOf("кот", "-кот", "дом", "кот"))
        val matches = LibraryTranscriptSearch(db).matches(id, "кот")
        assertEquals(SearchableTranscript("кот-кот дом кот").index.find("кот").size, matches.size)
        assertEquals(listOf(100L, 3100L), matches.map { it.startMs })
        assertEquals(listOf(2100L), LibraryTranscriptSearch(db).matches(id, "дом").map { it.startMs })
    }
    @Test fun queriesStartingInsideASplitPlainWordUseThatTokenRatherThanTheFirstToken() {
        val id = timedDocument("кот-пёс дом пёс", listOf("кот", "-пёс", "дом", "пёс"))
        assertEquals(listOf(1100L, 3100L), LibraryTranscriptSearch(db).matches(id, "пес").map { it.startMs })
        assertEquals(listOf(1100L), LibraryTranscriptSearch(db).matches(id, "пёс дом").map { it.startMs })
    }
    @Test fun differentSpacingAndUnicodeFormsKeepCharacterBasedTiming() {
        val id = timedDocument("Cafe\u0301—Ёлка\n\nCAFÉ", listOf("Café", "—ёлка", "cafe\u0301"))
        assertEquals(listOf(100L, 2100L), LibraryTranscriptSearch(db).matches(id, "café").map { it.startMs })
        assertEquals(listOf(1100L), LibraryTranscriptSearch(db).matches(id, "елка").map { it.startMs })
    }
    @Test fun unalignedTextKeepsPlainMatchesWithoutGuessingTheirTime() {
        val id = timedDocument("кот дом", listOf("совсем", "другое"))
        assertEquals(listOf(null), LibraryTranscriptSearch(db).matches(id, "кот").map { it.startMs })
    }

}
