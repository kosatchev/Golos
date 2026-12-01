package com.dimowner.audiorecorder.v2.app.editor

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.RecordOperations
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.editing.*
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class EditorSourceRecoveryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private lateinit var application: Application
    private lateinit var database: AppDatabase
    private lateinit var library: LibraryRepository
    private lateinit var prefs: PrefsV2
    private lateinit var audio: File
    private var id = 0L

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences("recording_library", 0).edit().clear().commit()
        database = Room.inMemoryDatabaseBuilder(application, AppDatabase::class.java).allowMainThreadQueries().build()
        prefs = mockk<PrefsV2>(relaxed = true) { every { recordedRecordId } returns -1L }
        library = LibraryRepository(application, database, prefs)
        audio = temporary.newFile("meeting.wav")
        RandomAccessFile(audio, "rw").use { file ->
            WaveFile.header(file, WaveFile.pcmFormat(8000, 1), 16000)
            repeat(8000) { file.writeShort(java.lang.Short.reverseBytes(10000.toShort()).toInt()) }
        }
        id = database.recordDao().insertRecord(RecordEntity(name = "meeting", path = audio.path,
            duration = 1000, created = 1, added = 1, removed = Long.MAX_VALUE, format = "wav", size = audio.length(),
            sampleRate = 8000, channelCount = 1, bitrate = 0, isBookmarked = false, isWaveformProcessed = true,
            isMovedToRecycle = false, amps = intArrayOf(1000, 1000, 1000)))
    }

    @After fun close() { store.clear(); database.close(); Dispatchers.resetMain() }
    private fun editor(saved: SavedStateHandle, operations: RecordOperations = mockk(relaxed = true)) =
        AudioEditorViewModel(application, saved, database, dispatcher,
            mockk(relaxed = true), library, operations).also { store.put("editor", it) }
    private fun restored(saved: SavedStateHandle) = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })

    @Test fun renamingOutsideTheEditorKeepsVerifiedDraftCursorUndoAndRedo() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to audio.path, "recordId" to id))
        val original = editor(saved); advanceUntilIdle()
        original.amplify(-6f)
        original.stageSplit(500, listOf("first.wav", "second.wav"))
        original.undo(); original.seek(400)
        val draft = original.state.draft
        val source = original.state.source
        val persisted = restored(saved)
        assertTrue(library.renameRecord(id, "interview"))
        val reopened = editor(persisted); advanceUntilIdle()
        assertEquals(draft, reopened.state.draft)
        assertEquals(source, reopened.state.source)
        assertEquals(400L, reopened.state.position)
        assertTrue(reopened.state.canUndo); assertTrue(reopened.state.canRedo)
        reopened.redo()
        assertEquals(500L, reopened.state.draft!!.splitPosition)
        assertEquals(listOf("first.wav", "second.wav"), reopened.state.draft!!.splitNames)
    }
    @Test fun movingUnchangedAudioBetweenDirectoriesKeepsTheVerifiedPlan() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to audio.path, "recordId" to id))
        val original = editor(saved); advanceUntilIdle()
        original.amplify(-6f); original.seek(400)
        val draft = original.state.draft
        val moved = File(temporary.newFolder("moved"), audio.name)
        assertTrue(audio.renameTo(moved))
        database.recordDao().updateLocation(id, moved.path)
        val reopened = editor(restored(saved)); advanceUntilIdle()
        assertEquals(draft, reopened.state.draft)
        assertEquals(moved.path, reopened.state.record!!.path)
        assertEquals(400L, reopened.state.position)
        assertTrue(reopened.state.canUndo)
    }
    @Test fun relocationDoesNotMakeAChangedSourceSafeToReplay() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to audio.path, "recordId" to id))
        val original = editor(saved); advanceUntilIdle()
        original.amplify(-6f)
        val moved = File(temporary.newFolder("changed"), audio.name)
        assertTrue(audio.renameTo(moved))
        RandomAccessFile(moved, "rw").use { it.seek(60); it.writeByte(123) }
        database.recordDao().updateLocation(id, moved.path)
        val reopened = editor(restored(saved)); advanceUntilIdle()
        assertFalse(reopened.state.draft!!.canSave)
        assertFalse(reopened.state.canUndo)
    }

    @Test fun aCommittedGainCannotBeReappliedFromARestoredDraftWithTheSamePathAndDuration() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to audio.path, "recordId" to id))
        val original = editor(saved)
        advanceUntilIdle()
        original.amplify(-6f)
        val segments = original.state.draft!!.segments
        val persisted = restored(saved)
        library.editRecord(id, 0, AudioEditAction.KEEP_RANGE, end = 1000, segments = AudioSegments.encode(segments))
        val committed = audio.readBytes()
        assertEquals(audio.path, database.recordDao().getRecordById(id)!!.path)
        assertEquals(1000L, database.recordDao().getRecordById(id)!!.duration)
        val reopened = editor(persisted)
        advanceUntilIdle()
        assertEquals("", reopened.state.error)
        assertFalse(reopened.state.draft!!.canSave)
        assertFalse(reopened.state.canUndo)
        assertEquals(0f, reopened.state.draft!!.segments.single().gainDb, 0f)
        assertArrayEquals(committed, audio.readBytes())
    }

    @Test fun replacingAudioWithTheSameSizeAndMetadataInvalidatesDraftAndSplitHistory() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to audio.path, "recordId" to id))
        val original = editor(saved)
        advanceUntilIdle()
        original.amplify(-6f)
        original.stageSplit(500, listOf("first.wav", "second.wav"))
        val persisted = restored(saved)
        RandomAccessFile(audio, "rw").use { file -> file.seek(60); file.writeByte(123) }
        val reopened = editor(persisted)
        advanceUntilIdle()
        assertEquals("", reopened.state.error)
        assertFalse(reopened.state.draft!!.canSave)
        assertNull(reopened.state.draft!!.splitPosition)
        assertNull(reopened.state.draft!!.splitNames)
        assertFalse(reopened.state.canUndo)
        assertFalse(reopened.state.canRedo)
    }

    @Test fun anUnchangedSourcePreservesTheDraftCursorAndUndoAfterRecreation() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to audio.path, "recordId" to id))
        val original = editor(saved)
        advanceUntilIdle()
        original.amplify(-6f)
        original.seek(400)
        val draft = original.state.draft
        library.setFlag(id, true)
        val reopened = editor(restored(saved))
        advanceUntilIdle()
        assertEquals(draft, reopened.state.draft)
        assertEquals(400L, reopened.state.position)
        assertTrue(reopened.state.canUndo)
        assertTrue(reopened.state.record!!.isBookmarked)
    }

    @Test fun aLegacyEffectPlanWithoutAnAudioIdentityIsNotReplayed() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to audio.path, "recordId" to id, "sourceDuration" to 1000L,
            "draftSegments" to AudioSegments.encode(listOf(AudioSegment(0, 1000, -6f)))))
        val reopened = editor(saved)
        advanceUntilIdle()
        assertEquals("", reopened.state.error)
        assertFalse(reopened.state.draft!!.canSave)
        assertFalse(reopened.state.canUndo)
        assertNotNull(saved.get<String>("sourceHash"))
    }

    @Test fun renamingThroughTheEditorKeepsTheVerifiedDraftAfterRecreation() = runTest(dispatcher) {
        val records = com.dimowner.audiorecorder.v2.data.RecordsDataSourceImpl(prefs, database.recordDao(),
            mockk(relaxed = true), com.dimowner.audiorecorder.v2.audio.BrokenRecordRestorer(), library)
        val saved = SavedStateHandle(mapOf("path" to audio.path, "recordId" to id))
        val original = editor(saved, RecordOperations(records, prefs))
        advanceUntilIdle()
        val source = original.state.source
        assertNotNull(source)
        original.amplify(-6f)
        original.seek(400)
        val draft = original.state.draft
        original.rename("interview")
        advanceUntilIdle()
        assertEquals("", original.state.error)
        assertEquals(File(temporary.root, "interview.wav").path, original.state.record!!.path)
        assertEquals(source, original.state.source)
        val reopened = editor(restored(saved))
        advanceUntilIdle()
        assertEquals("", reopened.state.error)
        assertEquals(draft, reopened.state.draft)
        assertEquals(source, reopened.state.source)
        assertEquals(400L, reopened.state.position)
        assertTrue(reopened.state.canUndo)
    }
}
