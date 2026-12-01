package com.dimowner.audiorecorder.v2.app.editor

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.model.PlaybackSpeed
import com.dimowner.audiorecorder.v2.data.room.RecordDao
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.editing.*
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AudioEditorViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val database = mockk<AppDatabase>()
    private val dao = mockk<RecordDao>()
    private val store = ViewModelStore()
    private val factory = mockk<EditorPlayerFactory>()
    private val player = mockk<ExoPlayer>(relaxed = true)
    private val library = mockk<LibraryRepository>()
    private val operations = mockk<com.dimowner.audiorecorder.v2.data.RecordOperations>()
    private var playerPosition = 0L
    private val listener = slot<Player.Listener>()
    private val record = RecordEntity(id = 7, name = "Meeting", duration = 3000, created = 0, added = 0,
        removed = Long.MAX_VALUE, path = "content://recordings/meeting.wav", format = "wav", size = 48000,
        sampleRate = 8000, channelCount = 1, bitrate = 128000, isBookmarked = false,
        isWaveformProcessed = true, isMovedToRecycle = false, amps = intArrayOf(1, 2, 3))

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        every { database.recordDao() } returns dao
        every { dao.getIdByPath(record.path) } returns record.id
        every { dao.getRecordById(record.id) } returns record
        coEvery { library.prepareEditorSource(any()) } answers {
            dao.getRecordById(firstArg())?.takeIf { it.duration > 0 && !it.isMovedToRecycle }
                ?.let { it to "%064x".format(it.id) }
        }
        every { factory.create() } returns player
        every { player.currentPosition } answers { playerPosition }
        every { player.addListener(capture(listener)) } returns Unit
        every { player.setMediaItem(any<MediaItem>(), any<Long>()) } answers { playerPosition = secondArg() }
    }
    @After fun cleanup() { store.clear(); Dispatchers.resetMain() }
    private fun editor(saved: SavedStateHandle): AudioEditorViewModel = AudioEditorViewModel(
        ApplicationProvider.getApplicationContext(), saved, database, dispatcher, factory, library, operations).also { store.put("editor", it) }

    @Test fun aVerifiedDraftSurvivesAnOpaqueDocumentUriChange() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to record.path, "recordId" to record.id))
        val original = editor(saved); advanceUntilIdle()
        original.amplify(-6f); original.seek(1400)
        val draft = original.state.draft
        val moved = record.copy(path = "content://different-provider/opaque%3Aitem-73")
        every { dao.getRecordById(record.id) } returns moved
        val reopened = editor(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })); advanceUntilIdle()
        assertEquals("", reopened.state.error)
        assertEquals(moved.path, reopened.state.record!!.path)
        assertEquals(draft, reopened.state.draft)
        assertEquals(1400L, reopened.state.position)
        assertTrue(reopened.state.canUndo)
    }

    @Test fun oversizedLegacyDraftIsCompactedAndRestoredWithUndoAndRedo() = runTest(dispatcher) {
        val draft = largeEditorDraft()
        val row = record.copy(duration = draft.originalDuration)
        every { dao.getRecordById(record.id) } returns row
        val saved = SavedStateHandle(mapOf("path" to row.path, "recordId" to row.id,
            "sourceDuration" to row.duration, "sourceHash" to "%064x".format(row.id),
            "draftSegments" to com.google.gson.Gson().toJson(draft.segments)))
        val vm = editor(saved)
        advanceUntilIdle()
        assertEquals("", vm.state.error)
        assertEquals(draft.segments, vm.state.draft!!.segments)
        assertTrue(saved.get<String>("draftSegments")!!.length < 32 * 1024)
        vm.setSelection(100, 200)
        val reopened = editor(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        advanceUntilIdle()
        assertEquals("", reopened.state.error)
        assertEquals(draft.segments, reopened.state.draft!!.segments)
        assertEquals(EditorSelection(draft.selection.duration, 100, 200), reopened.state.draft!!.selection)
        reopened.undo()
        assertEquals(EditorSelection(draft.selection.duration), reopened.state.draft!!.selection)
        reopened.redo()
        assertEquals(EditorSelection(draft.selection.duration, 100, 200), reopened.state.draft!!.selection)
        val parcel = android.os.Parcel.obtain()
        try {
            parcel.writeBundle(androidx.core.os.bundleOf(*saved.keys().map { it to saved.get<Any>(it) }.toTypedArray()))
            assertTrue(parcel.dataSize() < 256 * 1024)
        } finally { parcel.recycle() }
    }

    @Test fun playerContextSurvivesAFileTransferBeforeTheEditorOpens() = runTest(dispatcher) {
        val moved = record.copy(path = "content://new-folder/meeting.wav")
        every { dao.getRecordById(record.id) } returns moved
        val text = com.dimowner.audiorecorder.v2.transcription.TranscriptInteractionSnapshot(
            searchOpen = true, query = "meeting", withinSelection = true, selectingWords = true, activeMatch = 3)
        val incoming = PlayerEditorSession(record.id, record.path, 3000, 1800, 0, 2400, true, 2f, PlaybackSpeed.entries.last(), text)
        val saved = SavedStateHandle(mapOf("path" to record.path, "recordId" to record.id, "position" to 0L))
        val vm = editor(saved)
        vm.seedSession(incoming)
        advanceUntilIdle()
        assertEquals(moved.path, vm.state.record!!.path)
        assertEquals(EditorSelection(3000, 0, 2400), vm.state.draft!!.selection)
        assertEquals(1800L, vm.state.position)
        assertTrue(vm.state.loop); assertEquals(2f, vm.state.zoomLevel, 0f)
        assertEquals(PlaybackSpeed.entries.last(), vm.state.playbackSpeed)
        assertEquals(text, vm.state.initialTranscriptInteraction)
        assertFalse(vm.state.draft!!.isEdited)
        assertEquals("", vm.state.error)
        verify(exactly = 0) { dao.getIdByPath(any()) }
        vm.setSelection(600, 900); vm.seek(700)
        vm.seedSession(incoming.copy(position = 2200))
        assertEquals(EditorSelection(3000, 600, 900), vm.state.draft!!.selection)
        assertEquals(700L, vm.state.position)
    }
    @Test fun missingPlayerMarkersAndResetRemainAbsentAfterRecreationAndUndo() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to record.path, "recordId" to record.id))
        val vm = editor(saved)
        vm.seedSession(PlayerEditorSession(record.id, record.path, 3000, 1400))
        advanceUntilIdle()
        assertFalse(vm.state.draft!!.selection.hasMarkers)
        assertNull(vm.state.draft!!.selection.a); assertNull(vm.state.draft!!.selection.b)
        assertEquals(1400L, vm.state.position)
        vm.setSelection(0, 3000) // Explicitly selecting the whole file differs from no selection.
        assertTrue(vm.state.draft!!.selection.hasMarkers)
        vm.resetSelection()
        assertFalse(vm.state.draft!!.selection.hasMarkers)
        val reopened = editor(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        advanceUntilIdle()
        assertFalse(reopened.state.draft!!.selection.hasMarkers)
        reopened.undo()
        assertEquals(EditorSelection(3000, 0, 3000), reopened.state.draft!!.selection)
        reopened.undo()
        assertFalse(reopened.state.draft!!.selection.hasMarkers)
        reopened.redo(); reopened.redo()
        assertFalse(reopened.state.draft!!.selection.hasMarkers)
    }
    @Test fun aSinglePlayerMarkerDoesNotCreateTheOtherOneInTheEditor() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to record.path, "recordId" to record.id))
        val vm = editor(saved)
        vm.seedSession(PlayerEditorSession(record.id, record.path, 3000, 1400, a = 0))
        advanceUntilIdle()
        assertEquals(EditorSelection(3000, a = 0), vm.state.draft!!.selection)
        vm.resetSelection()
        assertFalse(vm.state.draft!!.selection.hasMarkers)
    }

    @Test fun absentNavigationRecordIdFallsBackToPathLookup() = runTest(dispatcher) {
        val vm = editor(SavedStateHandle(mapOf("path" to record.path, "recordId" to -1L, "position" to 1100L)))
        advanceUntilIdle()
        assertEquals(record.id, vm.state.record!!.id); assertEquals(1100L, vm.state.position)
        assertEquals("", vm.state.error)
    }
    @Test fun restoredEditorKeepsItsOwnCursorAndBoundsInsteadOfReapplyingThePlayerSession() = runTest(dispatcher) {
        val incoming = PlayerEditorSession(record.id, record.path, 3000, 2000, 100, 2400)
        val vm = editor(SavedStateHandle(mapOf("path" to record.path, "recordId" to record.id,
            "sourceDuration" to 3000L, "selectionStart" to 700L, "selectionEnd" to 1200L, "cursor" to 900L,
            PlayerEditorSession.KEY to incoming.toBundle())))
        advanceUntilIdle()
        assertEquals(EditorSelection(3000, 700, 1200), vm.state.draft!!.selection)
        assertEquals(900L, vm.state.position)
    }

    @Test fun selectingWordsReplacesBothBoundsAsOneUndoableStepWithoutMovingTheCursor() = runTest(dispatcher) {
        val vm = editor(SavedStateHandle(mapOf("path" to record.path, "position" to 1200L)))
        advanceUntilIdle()
        vm.setSelection(100, 500)
        vm.setSelection(1600, 2500)
        assertEquals(EditorSelection(3000, 1600, 2500), vm.state.draft!!.selection)
        assertEquals(1200L, vm.state.position)
        vm.undo()
        assertEquals(EditorSelection(3000, 100, 500), vm.state.draft!!.selection)
        vm.redo()
        assertEquals(EditorSelection(3000, 1600, 2500), vm.state.draft!!.selection)
        verify(exactly = 0) { dao.updateRecord(any()) }
    }

    @Test fun resettingABExitsWordSelectionPreservesRepeatAndIsUndoable() = runTest(dispatcher) {
        val vm = editor(SavedStateHandle(mapOf("path" to record.path)))
        advanceUntilIdle()
        vm.toggleLoop()
        vm.setSelection(500, 1500)
        val revision = vm.state.wordSelectionRevision
        vm.resetSelection()
        assertEquals(EditorSelection(3000), vm.state.draft!!.selection)
        assertTrue(vm.state.loop)
        assertEquals(revision + 1, vm.state.wordSelectionRevision)
        vm.undo()
        assertEquals(EditorSelection(3000, 500, 1500), vm.state.draft!!.selection)
        vm.resetSelection()
        val next = vm.state.wordSelectionRevision
        vm.resetSelection()
        assertEquals(next + 1, vm.state.wordSelectionRevision)
    }

    @Test fun previewRejectsAnOverlyComplexEffectWithoutCrashing() = runTest(dispatcher) {
        val curves = List(128) { GainEnvelope(listOf(GainPoint(0.0, 1.0))) }
        val segments = listOf(AudioSegment(0, 3000, envelopes = curves))
        val vm = editor(SavedStateHandle(mapOf("path" to record.path, "draftSegments" to AudioSegments.encode(segments))))
        advanceUntilIdle()
        assertNotNull(vm.state.draft)
        vm.previewLevel(LevelChange(1f))
        assertTrue(vm.state.error.isNotEmpty())
        verify(exactly = 0) { factory.create() }
    }
    @Test fun pendingCutPreviewPreservesDraftAndCursorAndResumesAfterPause() = runTest(dispatcher) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val file = java.io.File.createTempFile("editor-join", ".wav", context.cacheDir)
        java.io.RandomAccessFile(file, "rw").use { output ->
            WaveFile.header(output, WaveFile.pcmFormat(1000, 1), 6000)
            val pcm = java.nio.ByteBuffer.allocate(6000).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            repeat(3000) { pcm.putShort(10000.toShort()) }; output.write(pcm.array())
        }
        every { dao.getIdByPath(file.path) } returns record.id
        every { dao.getRecordById(record.id) } returns record.copy(path = file.path)
        val vm = editor(SavedStateHandle(mapOf("path" to file.path, "position" to 1800L)))
        advanceUntilIdle(); vm.setSelection(500, 1500)
        val before = vm.state.draft
        vm.previewDelete(JoinTransition()); runCurrent()
        assertEquals(before, vm.state.draft); assertEquals(1800L, vm.state.position)
        playerPosition = 400
        vm.pause()
        assertEquals(1800L, vm.state.position)
        vm.previewDelete(JoinTransition()); runCurrent()
        verify { player.setMediaItem(any<MediaItem>(), 400L) }
        vm.stopPreview()
        vm.previewTrim(CutTransitions()); runCurrent()
        assertEquals(before, vm.state.draft); assertEquals(1800L, vm.state.position)
        vm.stopPreview(); file.delete()
    }
    @Test fun tapSetsTheCursorAndOnlyTheRequestedBoundaryAsOneUndoableStep() = runTest(dispatcher) {
        val vm = editor(SavedStateHandle(mapOf("path" to record.path, "position" to 1500L)))
        advanceUntilIdle()
        vm.tapBoundary(500, true)
        assertEquals(500L, vm.state.position)
        assertEquals(EditorSelection(3000, 500), vm.state.draft!!.selection)
        vm.tapBoundary(2000, false)
        assertEquals(2000L, vm.state.position)
        assertEquals(EditorSelection(3000, 500, 2000), vm.state.draft!!.selection)
        vm.undo()
        assertEquals(500L, vm.state.position)
        assertEquals(3000L, vm.state.draft!!.selection.end)
        vm.redo()
        vm.tapBoundary(2500, true)
        assertEquals(EditorSelection(3000, 500, 2500), vm.state.draft!!.selection)
        assertEquals(2500L, vm.state.position)
        assertEquals("", vm.state.error)
        vm.tapBoundary(100, false)
        assertEquals(EditorSelection(3000, 100, 2500), vm.state.draft!!.selection)
        assertEquals("", vm.state.error)
    }
    @Test fun transitionsMuteTrimAndCrossfadeAreUndoableAndSurviveSavedState() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to record.path))
        val vm = editor(saved)
        advanceUntilIdle()
        val waveform = vm.state.waveform
        vm.setSelection(500, 1500)
        val selected = vm.state.draft
        vm.applyDelete(JoinTransition())
        assertEquals(1990L, vm.state.duration)
        assertTrue(vm.state.draft!!.segments.any { !it.layers.isNullOrEmpty() })
        vm.undo()
        assertEquals(selected, vm.state.draft)
        vm.applyTrim(CutTransitions(true, false))
        assertEquals(1000L, vm.state.duration)
        assertTrue(vm.state.draft!!.segments.needsPcm)
        vm.undo()
        vm.applyLevel(LevelChange(mute = true))
        assertSame(waveform, vm.state.waveform)
        val muted = vm.state.draft
        vm.undo(); assertEquals(selected, vm.state.draft)
        vm.redo(); assertEquals(muted, vm.state.draft)
        val reopened = editor(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        advanceUntilIdle()
        assertEquals(muted, reopened.state.draft)
        reopened.undo(); assertEquals(selected, reopened.state.draft)
        verify(exactly = 0) { dao.updateRecord(any()) }
    }
    @Test fun internalDeletionGainUndoAndRedoSurviveRecreationWithoutFileWrites() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to record.path))
        val vm = editor(saved)
        advanceUntilIdle()
        val waveform = vm.state.waveform
        vm.setSelection(500, 1500)
        vm.deleteSelection()
        assertEquals(2000L, vm.state.duration)
        assertEquals(listOf(AudioSegment(0, 500), AudioSegment(1500, 3000)), vm.state.draft!!.segments)
        vm.setSelection(250, 750)
        vm.amplify(6f)
        val gained = vm.state.draft!!
        vm.undo()
        assertTrue(vm.state.canRedo)
        assertTrue(vm.state.draft!!.segments.all { it.gainDb == 0f })
        vm.redo()
        assertEquals(gained, vm.state.draft)
        assertSame(waveform, vm.state.waveform)
        vm.undo()
        val recreated = editor(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        advanceUntilIdle()
        assertTrue(recreated.state.canRedo)
        recreated.redo()
        assertEquals(gained, recreated.state.draft)
        recreated.undo()
        recreated.setStart(300)
        assertFalse(recreated.state.canRedo)
        verify(exactly = 0) { dao.updateRecord(any()) }
    }
    @Test fun gainPreviewUsesActualPcmAndDetectsClippingWithoutApplyingTheDraft() = runTest(dispatcher) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val source = java.io.File.createTempFile("editor-gain", ".wav", context.cacheDir)
        java.io.RandomAccessFile(source, "rw").use { output ->
            WaveFile.header(output, WaveFile.pcmFormat(1000, 1), 6000)
            val pcm = java.nio.ByteBuffer.allocate(6000).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            repeat(3000) { pcm.putShort(20000.toShort()) }
            output.write(pcm.array())
        }
        every { dao.getIdByPath(source.path) } returns record.id
        every { dao.getRecordById(record.id) } returns record.copy(path = source.path)
        val vm = editor(SavedStateHandle(mapOf("path" to source.path)))
        advanceUntilIdle()
        vm.setSelection(500, 1500)
        val draft = vm.state.draft
        vm.checkGain(6f)
        advanceUntilIdle()
        assertEquals(true, vm.state.gainClipping)
        vm.checkGain(-6f)
        advanceUntilIdle()
        assertEquals(false, vm.state.gainClipping)
        vm.previewGain(6f)
        runCurrent()
        val item = slot<MediaItem>()
        verify { player.setMediaItem(capture(item), any<Long>()) }
        val path = requireNotNull(item.captured.localConfiguration).uri.path!!
        val info = WaveFile.inspect(java.io.File(path))!!
        java.io.RandomAccessFile(path, "r").use { input ->
            input.seek(info.dataOffset)
            assertEquals(32767, java.lang.Short.reverseBytes(input.readShort()).toInt())
            assertEquals(1000L, info.duration)
        }
        assertEquals(0L, item.captured.clippingConfiguration.startPositionMs)
        assertEquals(1000L, item.captured.clippingConfiguration.endPositionMs)
        assertEquals(draft, vm.state.draft)
        // All later checks and previews use the prepared PCM even if the source disappears.
        vm.pause(); assertTrue(source.delete())
        vm.checkGain(-3f)
        advanceUntilIdle()
        assertFalse(vm.state.gainCheckFailed)
        vm.amplify(6f)
        vm.preview()
        runCurrent()
        assertTrue(vm.state.isPlaying)
        vm.pause()
        store.clear()
        runCurrent()
        assertFalse(java.io.File(path).exists())
    }
    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun persistedDecoderGainsUseThePlayersDisplayScaleWithoutDecoding() = runTest(dispatcher) {
        every { dao.getRecordById(record.id) } returns record.copy(amps = intArrayOf(0, 20, 60, 100, 150, 181))
        val vm = editor(SavedStateHandle(mapOf("path" to record.path)))
        advanceUntilIdle()
        val image = android.graphics.Bitmap.createBitmap(120, 200, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(image)
        canvas.drawColor(android.graphics.Color.WHITE)
        vm.state.waveform!!.draw(canvas, 0f, 120f, 120f, 100f, 80f, android.graphics.Color.BLUE)
        assertEquals(android.graphics.Color.BLUE, image.getPixel(110, 60))
    }

    @Test fun reopeningTheEditorRestoresTheDraftAndNeverWritesAudioOrTheDatabase() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to record.path, "position" to 1200L))
        val first = editor(saved)
        advanceUntilIdle()
        assertEquals(1200L, first.state.position)
        first.setStart(400)
        first.setEnd(2400)
        first.seek(900)
        first.toggleLoop()
        first.speed(PlaybackSpeed.X0_5)
        val reopened = editor(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        advanceUntilIdle()
        assertEquals(EditorSelection(3000, 400, 2400), reopened.state.draft!!.selection)
        assertEquals(900L, reopened.state.position)
        assertTrue(reopened.state.loop)
        assertEquals(PlaybackSpeed.X0_5, reopened.state.playbackSpeed)
        verify(exactly = 0) { dao.updateRecord(any()) }
        verify(exactly = 0) { database.editDao() }
    }

    @Test fun splittingIsAWorkingStepThatCanBeUndoneBeforeSave() = runTest(dispatcher) {
        val vm = editor(SavedStateHandle(mapOf("path" to record.path, "position" to 1200L)))
        advanceUntilIdle()
        vm.stageSplit(1200, listOf("First.wav", "Second.wav"))
        assertEquals(AudioEditAction.SPLIT, vm.state.draft!!.action)
        assertTrue(vm.state.draft!!.canSave)
        vm.seek(2300)
        assertEquals(1200L, vm.state.draft!!.splitPosition)
        vm.undo()
        assertEquals(AudioEditAction.KEEP_RANGE, vm.state.draft!!.action)
        assertFalse(vm.state.draft!!.canSave)
        assertEquals(1200L, vm.state.position)
        assertFalse(vm.state.canUndo)
        coVerify(exactly = 0) { library.editRecord(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test fun successiveCutsChangeTheWorkingTrackAndUndoReturnsOneStepAtATime() = runTest(dispatcher) {
        val vm = editor(SavedStateHandle(mapOf("path" to record.path)))
        advanceUntilIdle()
        val waveform = vm.state.waveform
        vm.setSelection(500, 2500)
        assertFalse(vm.state.draft!!.canSave)
        vm.selectAction(AudioEditAction.KEEP_RANGE)
        assertEquals(2000L, vm.state.duration)
        assertEquals(500L, vm.state.draft!!.sourceStart)
        vm.seek(300)
        vm.selectAction(AudioEditAction.DELETE_BEFORE)
        assertEquals(1700L, vm.state.duration)
        assertEquals(800L, vm.state.draft!!.sourceStart)
        vm.seek(1000)
        vm.selectAction(AudioEditAction.DELETE_AFTER)
        assertEquals(1000L, vm.state.duration)
        assertEquals(1800L, vm.state.draft!!.sourceEnd)
        vm.undo()
        assertEquals(1700L, vm.state.duration)
        assertEquals(1000L, vm.state.position)
        vm.undo()
        assertEquals(2000L, vm.state.duration)
        assertEquals(300L, vm.state.position)
        vm.undo()
        assertEquals(3000L, vm.state.duration)
        assertEquals(EditorSelection(3000, 500, 2500), vm.state.draft!!.selection)
        vm.undo()
        assertEquals(EditorSelection(3000), vm.state.draft!!.selection)
        assertFalse(vm.state.canUndo)
        assertSame(waveform, vm.state.waveform)
        verify(exactly = 0) { dao.updateRecord(any()) }
        coVerify(exactly = 0) { library.editRecord(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test fun draggingABoundaryIsOneUndoStepRegardlessOfTheNumberOfUpdates() = runTest(dispatcher) {
        val vm = editor(SavedStateHandle(mapOf("path" to record.path)))
        advanceUntilIdle()
        vm.beginSelectionGesture()
        for (position in 100L..500L step 100) vm.setStart(position)
        vm.finishSelectionGesture()
        assertEquals(500L, vm.state.draft!!.selection.start)
        vm.undo()
        assertEquals(0L, vm.state.draft!!.selection.start)
        assertFalse(vm.state.canUndo)
    }

    @Test fun playbackUsesTheOriginalSourceOffsetAfterCuttingTheWorkingTrack() = runTest(dispatcher) {
        val vm = editor(SavedStateHandle(mapOf("path" to record.path)))
        advanceUntilIdle()
        vm.setSelection(500, 2500); vm.selectAction(AudioEditAction.KEEP_RANGE)
        vm.setSelection(200, 1200); vm.seek(400); vm.preview()
        verify { player.setMediaItem(match { it.clippingConfiguration.startPositionMs == 700L &&
            it.clippingConfiguration.endPositionMs == 1700L }, 200L) }
        playerPosition = 500
        vm.pause()
        assertEquals(700L, vm.state.position)
    }

    @Test fun waveformGeometryIsReusedForScrollingZoomBoundariesAndPlayback() = runTest(dispatcher) {
        val vm = editor(SavedStateHandle(mapOf("path" to record.path)))
        advanceUntilIdle()
        val waveform = vm.state.waveform
        assertNotNull(waveform)
        vm.seek(1500)
        vm.viewport(1700, 4f)
        vm.setStart(500)
        vm.setEnd(2500)
        vm.preview()
        vm.pause()
        vm.stop()
        advanceUntilIdle()
        assertSame(waveform, vm.state.waveform)
        assertFalse(vm.state.waveformLoading)
    }

    @Test fun aMissingPersistedWaveformIsDecodedOnceForTheWholeEditingSession() = runTest(dispatcher) {
        every { dao.getRecordById(record.id) } returns record.copy(amps = intArrayOf())
        io.mockk.mockkConstructor(EditorWaveformLoader::class)
        try {
            every { anyConstructed<EditorWaveformLoader>().load(any(), record.path, 0, record.duration, any(), any()) } returns
                EditorWaveformData(0, record.duration, intArrayOf(1, 100, 10))
            val vm = editor(SavedStateHandle(mapOf("path" to record.path)))
            advanceUntilIdle()
            val waveform = vm.state.waveform
            assertNotNull(waveform)
            repeat(5) { vm.seek(it * 400L); vm.viewport(it * 300L, it.toFloat()) }
            advanceUntilIdle()
            assertSame(waveform, vm.state.waveform)
            verify(exactly = 1) { anyConstructed<EditorWaveformLoader>().load(any(), any(), any(), any(), any(), any()) }
        } finally { io.mockk.unmockkConstructor(EditorWaveformLoader::class) }
    }

    @Test fun undoHistoryAndTheWorkingRangeSurviveReopening() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to record.path))
        val vm = editor(saved)
        advanceUntilIdle()
        vm.setSelection(500, 2500)
        vm.selectAction(AudioEditAction.KEEP_RANGE)
        val reopened = editor(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        advanceUntilIdle()
        assertEquals(2000L, reopened.state.duration)
        assertEquals(500L, reopened.state.draft!!.sourceStart)
        reopened.undo()
        assertEquals(3000L, reopened.state.duration)
        assertEquals(EditorSelection(3000, 500, 2500), reopened.state.draft!!.selection)
        reopened.undo()
        assertEquals(EditorSelection(3000), reopened.state.draft!!.selection)
        assertFalse(reopened.state.canUndo)
        verify(exactly = 0) { dao.updateRecord(any()) }
    }

    @Test fun aFileReplacedWhileTheProcessWasGoneDoesNotReceiveTheSameTrimAgain() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to record.path))
        val first = editor(saved)
        advanceUntilIdle()
        first.setStart(500)
        first.setEnd(2500)
        every { dao.getRecordById(record.id) } returns record.copy(path = "content://recordings/edited.wav", duration = 2000)
        val reopened = editor(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        advanceUntilIdle()
        assertEquals("content://recordings/edited.wav", reopened.state.record!!.path)
        assertEquals(EditorSelection(2000), reopened.state.draft!!.selection)
        assertFalse(reopened.state.draft!!.canSave)
    }

    @Test fun playStartsAtTheCursorAndPauseResumesFromTheActualAudioPosition() = runTest(dispatcher) {
        val vm = editor(SavedStateHandle(mapOf("path" to record.path)))
        advanceUntilIdle()
        vm.setStart(400)
        vm.setEnd(2400)
        vm.seek(900)
        vm.preview()
        assertTrue(vm.state.isPlaying)
        verify { player.setMediaItem(match { it.clippingConfiguration.startPositionMs == 400L &&
            it.clippingConfiguration.endPositionMs == 2400L }, 500L) }
        playerPosition = 950
        vm.preview()
        assertFalse(vm.state.isPlaying)
        assertEquals(1350L, vm.state.position)
        vm.preview()
        verify { player.setMediaItem(any<MediaItem>(), 950L) }
        verify(exactly = 1) { factory.create() }
        vm.pause()
    }

    @Test fun stopReturnsToTheSelectedStartWhileLeavingTheScreenOnlyPauses() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to record.path))
        val vm = editor(saved)
        advanceUntilIdle()
        vm.setStart(600)
        vm.seek(1700)
        vm.preview()
        playerPosition = 1200
        vm.stopPreview()
        assertEquals(1800L, vm.state.position)
        vm.stop()
        assertEquals(600L, vm.state.position)
        assertEquals(600L, saved.get<Long>("cursor"))
        assertFalse(vm.state.isPlaying)
        vm.preview()
        verify { player.setMediaItem(any<MediaItem>(), 0L) }
        vm.pause()
    }

    @Test fun playOutsideTheSelectionRestartsAtAAndAppliesRepeatAndSpeed() = runTest(dispatcher) {
        val vm = editor(SavedStateHandle(mapOf("path" to record.path)))
        advanceUntilIdle()
        vm.setStart(500)
        vm.setEnd(2000)
        for (position in listOf(100L, 2000L, 2500L)) {
            vm.seek(position)
            vm.preview()
            assertEquals(500L, vm.state.position)
            vm.pause()
        }
        vm.toggleLoop()
        vm.speed(PlaybackSpeed.X0_5)
        verify { player.repeatMode = Player.REPEAT_MODE_ONE }
        verify { player.setPlaybackSpeed(0.5f) }
        vm.toggleLoop()
        verify { player.repeatMode = Player.REPEAT_MODE_OFF }
    }

    @Test fun renameKeepsTheDraftAndReopensTheRenamedFile() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to record.path))
        val vm = editor(saved)
        advanceUntilIdle()
        vm.setStart(500)
        vm.setEnd(2300)
        vm.seek(1200)
        val renamed = record.copy(name = "Interview", path = "content://recordings/interview.wav")
        coEvery { operations.rename(record.id, "Interview") } coAnswers {
            every { dao.getRecordById(record.id) } returns renamed
            com.dimowner.audiorecorder.v2.data.RecordResult.Success(Unit)
        }
        val waveform = vm.state.waveform
        vm.rename(" Interview ")
        assertTrue(vm.state.isRenaming)
        advanceUntilIdle()
        assertFalse(vm.state.isRenaming)
        assertEquals(renamed, vm.state.record)
        assertSame(waveform, vm.state.waveform)
        assertEquals(1200L, vm.state.position)
        val reopened = editor(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        advanceUntilIdle()
        assertEquals(renamed, reopened.state.record)
        assertEquals(EditorSelection(3000, 500, 2300), reopened.state.draft!!.selection)
        coVerify(exactly = 1) { operations.rename(record.id, "Interview") }
    }

    @Test fun reachingTheEndStopsAtBAndTheNextPlayStartsAtA() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf("path" to record.path))
        val vm = editor(saved)
        advanceUntilIdle()
        vm.setStart(500)
        vm.setEnd(2000)
        vm.preview()
        every { player.playbackState } returns Player.STATE_ENDED
        listener.captured.onEvents(player, mockk(relaxed = true))
        assertFalse(vm.state.isPlaying)
        assertEquals(2000L, vm.state.position)
        assertEquals(2000L, saved.get<Long>("cursor"))
        vm.preview()
        assertEquals(500L, vm.state.position)
        vm.pause()
    }

    @Test fun aFailedOrInvalidRenameKeepsTheCurrentFileAndSelection() = runTest(dispatcher) {
        val vm = editor(SavedStateHandle(mapOf("path" to record.path)))
        advanceUntilIdle()
        vm.setStart(700)
        vm.rename("../invalid")
        advanceUntilIdle()
        coVerify(exactly = 0) { operations.rename(any(), any()) }
        coEvery { operations.rename(record.id, "Duplicate") } throws java.io.IOException("File exists")
        vm.rename("Duplicate")
        advanceUntilIdle()
        assertEquals(record, vm.state.record)
        assertEquals(700L, vm.state.draft!!.selection.start)
        assertFalse(vm.state.isRenaming)
        assertTrue(vm.state.error.isNotEmpty())
    }
}
