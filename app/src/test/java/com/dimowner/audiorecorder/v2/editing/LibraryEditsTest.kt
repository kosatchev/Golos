package com.dimowner.audiorecorder.v2.editing

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.room.AppDatabase
import com.dimowner.audiorecorder.v2.data.room.RecordEntity
import com.dimowner.audiorecorder.v2.library.SafStorage
import com.dimowner.audiorecorder.v2.transcription.Transcript
import com.dimowner.audiorecorder.v2.transcription.TranscriptFiles
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class LibraryEditsTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var edits: LibraryEdits
    private lateinit var context: Context
    private lateinit var source: File
    private var id = 0L
    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        source = temporary.newFile("meeting.wav")
        RandomAccessFile(source, "rw").use { out ->
            WaveFile.header(out, WaveFile.pcmFormat(8000, 1), 48000); out.write(ByteArray(48000) { (it % 251).toByte() })
        }
        id = db.recordDao().insertRecord(RecordEntity(name = "Meeting", path = source.path, duration = 3000,
            created = 1, added = 1, removed = Long.MAX_VALUE, format = "wav", size = source.length(), sampleRate = 8000,
            channelCount = 1, bitrate = 128000, isBookmarked = true, isWaveformProcessed = true,
            isMovedToRecycle = false, amps = intArrayOf(1,2,3,4,5,6), description = "Keep note"))
        db.transcriptDao().save(Transcript(id, state = Transcript.DONE, text = "Оригинальный текст", progress = 100))
        TranscriptFiles(context, db).ensure(id)
        edits = LibraryEdits(context, db, SafStorage(context))
    }
    @After fun close() { db.close() }
    @Test fun compactLargePlanSavesAndRestoresTheOriginalAudio() {
        val original = source.readBytes()
        val curves = List(12) { GainEnvelope(listOf(GainPoint(0.0, 1.0), GainPoint(1.0, 0.99), GainPoint(8.0, 0.99), GainPoint(10.0, 1.0))) }
        val timeline = List(300) { AudioSegment(it * 10L, it * 10L + 10, envelopes = curves) }
        assertTrue(Gson().toJson(timeline).length > 256 * 1024)
        val plan = AudioSegments.encode(timeline)
        assertTrue(plan.length < 256 * 1024)
        val preview = temporary.newFile("large-preview.wav")
        PcmEdits.render(source, preview, timeline) {}
        edits.apply(id, 0, AudioEditAction.KEEP_RANGE, end = 3000, segments = plan) {}
        assertArrayEquals(preview.readBytes(), File(db.recordDao().getRecordById(id)!!.path).readBytes())
        edits.apply(id, 0, AudioEditAction.RESTORE) {}
        assertArrayEquals(original, File(db.recordDao().getRecordById(id)!!.path).readBytes())
    }
    @Test fun restoringOriginalAlsoRestoresItsTimedTokensAndDocument() {
        val hash = SafStorage(context).digest(source.path)
        val document = com.dimowner.audiorecorder.v2.transcription.TimedTranscript(text="Речь",
            sourceHash=hash,durationMs=3000,engineId="test",completedSamples=48000,
            tokens=listOf(com.dimowner.audiorecorder.v2.transcription.SpeechToken(1,"▁Речь",200,240)))
        db.transcriptDao().delete(id)
        db.transcriptDao().save(Transcript(id,state=Transcript.DONE,text=document.text,
            sourceHash=hash,alignmentJson=document.encode(),audioDurationMs=3000))
        TranscriptFiles(context,db).ensure(id)
        edits.apply(id,500,AudioEditAction.KEEP_RANGE,end=2500) {}
        assertNotNull(db.transcriptDao().get(id))
        edits.apply(id,0,AudioEditAction.RESTORE) {}
        assertEquals(document, TranscriptFiles(context,db).readTimed(id))
        val restoredAudio = File(db.recordDao().getRecordById(id)!!.path)
        assertTrue(File(restoredAudio.parentFile,restoredAudio.name + ".golos").exists())
    }

    @Test fun crossfadeAndMuteSaveTheSamePcmAsPreviewAndRestoreTheOriginal() {
        val original = source.readBytes()
        val timeline = joinSegments(listOf(AudioSegment(0, 1000)), listOf(AudioSegment(2000, 3000)), JoinTransition())
            .level(100, 500, LevelChange(mute = true))
        val preview = temporary.newFile("preview.wav")
        val expected = PcmEdits.render(source, preview, timeline) {}
        edits.apply(id, 0, AudioEditAction.KEEP_RANGE, end = timeline.timelineDuration, segments = AudioSegments.encode(timeline)) {}
        val saved = db.recordDao().getRecordById(id)!!
        assertEquals(1990L, saved.duration)
        assertArrayEquals(preview.readBytes(), File(saved.path).readBytes())
        assertArrayEquals(expected.amplitudes, saved.amps)
        edits.apply(id, 0, AudioEditAction.RESTORE) {}
        assertArrayEquals(original, File(db.recordDao().getRecordById(id)!!.path).readBytes())
    }
    @Test fun composedTimelineSavesJoinedAudioAndCanRestoreExactOriginal() {
        val original = source.readBytes()
        val info = WaveFile.inspect(source)!!
        val timeline = listOf(AudioSegment(500, 1000), AudioSegment(2000, 2500))
        edits.apply(id, 0, AudioEditAction.KEEP_RANGE, end = 1000, segments = AudioSegments.encode(timeline)) {}
        val saved = db.recordDao().getRecordById(id)!!
        assertEquals(1000L, saved.duration)
        assertTrue(saved.isWaveformProcessed)
        val result = WaveFile.inspect(File(saved.path))!!
        RandomAccessFile(saved.path, "r").use { input ->
            input.seek(result.dataOffset)
            val pcm = ByteArray(result.dataBytes.toInt()).also(input::readFully)
            val start = info.dataOffset.toInt()
            assertArrayEquals(original.copyOfRange(start + 8000, start + 16000) +
                original.copyOfRange(start + 32000, start + 40000), pcm)
        }
        edits.apply(id, 0, AudioEditAction.RESTORE) {}
        assertArrayEquals(original, File(db.recordDao().getRecordById(id)!!.path).readBytes())
    }
    @Test fun splitAfterDeletingAndGainUsesWorkingTimeAndChosenNames() {
        val timeline = listOf(AudioSegment(0, 1000, -6f), AudioSegment(2000, 3000))
        val ids = edits.apply(id, 500, AudioEditAction.SPLIT, end = 2000,
            segments = AudioSegments.encode(timeline), splitNames = listOf("first.wav", "second.wav")) {}
        assertEquals(listOf(500L, 1500L), ids.map { db.recordDao().getRecordById(it)!!.duration })
        assertEquals(listOf("first.wav", "second.wav"), ids.map { File(db.recordDao().getRecordById(it)!!.path).name })
    }
    @Test fun invalidSegmentPlanDoesNotArchiveOrChangeSource() {
        val before = source.readBytes()
        assertThrows(IllegalArgumentException::class.java) {
            edits.apply(id, 0, AudioEditAction.KEEP_RANGE, segments = AudioSegments.encode(listOf(AudioSegment(0, 4000)))) {}
        }
        assertArrayEquals(before, source.readBytes())
        assertNull(db.editDao().origin(id))
    }

    @Test fun keepingASelectionTrimsBothEndsAndRestoresTheExactOriginal() {
        val bytes = source.readBytes()
        val originalInfo = WaveFile.inspect(source)!!
        val ids = edits.apply(id, 500, AudioEditAction.KEEP_RANGE, end = 2500) {}
        assertEquals(listOf(id), ids)
        val record = db.recordDao().getRecordById(id)!!
        assertEquals(2000L, record.duration)
        assertArrayEquals(intArrayOf(2, 3, 4, 5), record.amps)
        assertTrue(record.isBookmarked)
        assertEquals("Keep note", record.description)
        assertNotNull(db.transcriptDao().get(id))
        val trimmed = WaveFile.inspect(File(record.path))!!
        RandomAccessFile(record.path, "r").use { input ->
            input.seek(trimmed.dataOffset)
            val data = ByteArray(trimmed.dataBytes.toInt()).also(input::readFully)
            assertArrayEquals(bytes.copyOfRange(originalInfo.dataOffset.toInt() + 8000,
                originalInfo.dataOffset.toInt() + 40000), data)
        }
        edits.apply(id, 0, AudioEditAction.RESTORE) {}
        assertArrayEquals(bytes, File(db.recordDao().getRecordById(id)!!.path).readBytes())
        assertEquals("Оригинальный текст", TranscriptFiles(context, db).read(id))
    }

    @Test fun anInvalidSelectionDoesNotArchiveOrChangeTheRecording() {
        val bytes = source.readBytes()
        assertThrows(IllegalArgumentException::class.java) {
            edits.apply(id, 2000, AudioEditAction.KEEP_RANGE, end = 1000) {}
        }
        assertArrayEquals(bytes, source.readBytes())
        assertNull(db.editDao().origin(id))
        assertTrue(db.editDao().jobs().isEmpty())
        assertEquals("Оригинальный текст", TranscriptFiles(context, db).read(id))
    }
    @Test fun splitArchivesOriginalAndTextThenUpdatesBothRealFiles() {
        val bytes = source.readBytes()
        val ids = edits.apply(id, 1500, AudioEditAction.SPLIT) {}
        assertEquals(id, ids.first()); assertEquals(2, ids.size)
        val a = db.recordDao().getRecordById(ids[0])!!; val b = db.recordDao().getRecordById(ids[1])!!
        assertEquals(1500L, a.duration); assertEquals(1500L, b.duration)
        assertTrue(File(a.path).exists()); assertTrue(File(b.path).exists()); assertFalse(source.exists())
        assertArrayEquals(intArrayOf(1,2,3), a.amps); assertArrayEquals(intArrayOf(4,5,6), b.amps)
        assertEquals("Keep note", b.description); assertTrue(a.isBookmarked)
        assertNotNull(db.transcriptDao().get(id)); assertFalse(File(temporary.root, "meeting.txt").exists())
        val origin = db.editDao().origin(id)!!
        assertArrayEquals(bytes, File(origin.audio).readBytes())
        assertEquals("Оригинальный текст", File(origin.text).readText())
        assertEquals(origin.audio, db.editDao().origin(ids[1])!!.audio)
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun splitUsesBothChosenFileNamesAndRetainsTheOriginal() {
        val bytes = source.readBytes()
        val ids = edits.apply(id, 1000, AudioEditAction.SPLIT, splitNames = listOf("First.wav", "Second.wav")) {}
        val first = db.recordDao().getRecordById(ids[0])!!
        val second = db.recordDao().getRecordById(ids[1])!!
        assertEquals("First", first.name); assertEquals("Second", second.name)
        assertEquals("First.wav", File(first.path).name); assertEquals("Second.wav", File(second.path).name)
        assertEquals(1000L, first.duration); assertEquals(2000L, second.duration)
        assertArrayEquals(bytes, File(db.editDao().origin(id)!!.audio).readBytes())
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun savingASeriesOfWorkingCutsWritesExactlyTheFinalSourceInterval() {
        val original = source.readBytes()
        val sourceInfo = WaveFile.inspect(source)!!
        val initial = com.dimowner.audiorecorder.v2.app.editor.EditorDraft(
            com.dimowner.audiorecorder.v2.app.editor.EditorSelection(3000))
        val draft = initial.crop(500, 2500).crop(300, 2000).crop(0, 1000)
        assertEquals(800L, draft.sourceStart); assertEquals(1800L, draft.sourceEnd)
        assertArrayEquals(original, source.readBytes())
        val result = edits.apply(id, draft.sourceStart, AudioEditAction.KEEP_RANGE, end = draft.sourceEnd) {}.single()
        val path = db.recordDao().getRecordById(result)!!.path
        val outputInfo = WaveFile.inspect(File(path))!!
        val output = File(path).readBytes()
        assertEquals(1000L, outputInfo.duration)
        assertArrayEquals(original.copyOfRange(sourceInfo.dataOffset.toInt() + 800 * 16, sourceInfo.dataOffset.toInt() + 1800 * 16),
            output.copyOfRange(outputInfo.dataOffset.toInt(), outputInfo.dataOffset.toInt() + outputInfo.dataBytes.toInt()))
    }

    @Test fun savingASplitOfTheWorkingRangeExcludesPreviouslyCutEnds() {
        val ids = edits.apply(id, 1500, AudioEditAction.SPLIT, end = 2500, sourceStart = 500,
            splitNames = listOf("First.wav", "Second.wav")) {}
        assertEquals(listOf(1000L, 1000L), ids.map { db.recordDao().getRecordById(it)!!.duration })
        assertEquals(listOf("First", "Second"), ids.map { db.recordDao().getRecordById(it)!!.name })
    }

    @Test fun aChosenSplitNameCollisionNeverChangesAnyExistingFile() {
        val bytes = source.readBytes()
        val existing = temporary.newFile("Second.wav").apply { writeText("Unrelated user file") }
        assertThrows(AudioSplitNameConflict::class.java) {
            edits.apply(id, 1000, AudioEditAction.SPLIT, splitNames = listOf("First.wav", "Second.wav")) {}
        }
        assertEquals("Unrelated user file", existing.readText())
        assertArrayEquals(bytes, source.readBytes())
        assertFalse(File(temporary.root, "First.wav").exists())
        assertNull(db.editDao().origin(id))
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun cancellingANamedSplitRollsBackBothChosenOutputs() {
        val bytes = source.readBytes()
        assertThrows(CancellationException::class.java) {
            edits.apply(id, 1000, AudioEditAction.SPLIT, splitNames = listOf("First.wav", "Second.wav"),
                beforeCommit = { throw CancellationException() }) {}
        }
        assertArrayEquals(bytes, source.readBytes())
        assertFalse(File(temporary.root, "First.wav").exists()); assertFalse(File(temporary.root, "Second.wav").exists())
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun splittingDoesNotAccidentallyAdoptAnUnrelatedSameNameTxt() {
        val existing = temporary.newFile("First.txt").apply { writeText("Unrelated transcript") }
        assertThrows(AudioSplitNameConflict::class.java) {
            edits.apply(id, 1000, AudioEditAction.SPLIT, splitNames = listOf("First.wav", "Second.wav")) {}
        }
        assertEquals("Unrelated transcript", existing.readText())
        assertTrue(source.exists()); assertEquals(1, db.recordDao().getAllRecords().size)
    }

    @Test fun recoveryHandlesACrashBetweenRenamingAnOutputAndSavingItsNewPath() {
        val renamed = temporary.newFile("First.wav").apply { writeText("Verified generated part") }
        val job = LibraryEdits.Journal("renamed", created = mutableListOf(
            LibraryEdits.Reservation(temporary.root.path, "random-staging.wav", File(temporary.root, "random-staging.wav").path,
                finalName = renamed.name, sha256 = SafStorage(context).digest(renamed.path))))
        db.editDao().save(EditJob(job.id, Gson().toJson(job)))
        edits.recover()
        assertFalse(renamed.exists()); assertTrue(source.exists()); assertTrue(db.editDao().jobs().isEmpty())
    }
    @Test fun repeatedEditsRetainTheFirstOriginalAndRestoreReplacesTheCurrentRecord() {
        val bytes = source.readBytes()
        edits.apply(id, 1500, AudioEditAction.DELETE_AFTER) {}
        val original = db.editDao().origin(id)!!
        edits.apply(id, 500, AudioEditAction.DELETE_BEFORE) {}
        assertEquals(original.audio, db.editDao().origin(id)!!.audio)
        assertEquals(1000L, db.recordDao().getRecordById(id)!!.duration)
        val restored = edits.apply(id, 0, AudioEditAction.RESTORE) {}.single()
        assertEquals(id, restored)
        val record = db.recordDao().getRecordById(restored)!!
        assertEquals(3000L, record.duration); assertArrayEquals(bytes, File(record.path).readBytes())
        assertEquals(1, db.recordDao().getAllRecords().size)
        assertEquals("Meeting", record.name)
        assertEquals("Оригинальный текст", TranscriptFiles(context, db).read(restored))
        assertEquals("Keep note", record.description)
    }
    @Test fun editingBothSplitBranchesAndARestoredRecordKeepsOnePhysicalOriginal() {
        val bytes = source.readBytes()
        val workRoot = File(context.cacheDir, "audio-edits")
        val consumed = mutableListOf(source.path)
        val parts = edits.apply(id, 1500, AudioEditAction.SPLIT) {}
        val origin = db.editDao().origin(id)!!
        val archive = File(origin.audio).parentFile!!
        val archivedFiles = archive.listFiles()!!.associate { it.name to it.readBytes().toList() }

        consumed += db.recordDao().getRecordById(parts[0])!!.path
        edits.apply(parts[0], 500, AudioEditAction.DELETE_BEFORE) {}
        consumed += db.recordDao().getRecordById(parts[1])!!.path
        edits.apply(parts[1], 1000, AudioEditAction.DELETE_AFTER) {}
        consumed += db.recordDao().getRecordById(parts[0])!!.path
        val splitAgain = edits.apply(parts[0], 500, AudioEditAction.SPLIT) {}
        consumed += db.recordDao().getRecordById(splitAgain[1])!!.path
        val restored = edits.apply(splitAgain[1], 0, AudioEditAction.RESTORE) {}.single()
        consumed += db.recordDao().getRecordById(restored)!!.path
        edits.apply(restored, 1000, AudioEditAction.DELETE_AFTER) {}

        val current = db.recordDao().getAllRecords()
        assertEquals(3, current.size)
        current.forEach { record ->
            assertTrue(File(record.path).exists())
            assertEquals(origin.copy(recordId = record.id), db.editDao().origin(record.id))
        }
        assertEquals(listOf(archive.path), File(temporary.root, ORIGINALS_DIRECTORY).listFiles()!!.map { it.path })
        assertEquals(setOf("original.wav", "original.txt", "metadata.json"), archive.listFiles()!!.map { it.name }.toSet())
        assertEquals(archivedFiles, archive.listFiles()!!.associate { it.name to it.readBytes().toList() })
        assertArrayEquals(bytes, File(origin.audio).readBytes())
        consumed.filterNot { path -> current.any { it.path == path } }.forEach { assertFalse("Intermediate working version remains: $it", File(it).exists()) }
        assertEquals(current.map { it.path }.toSet(), temporary.root.listFiles()!!.filter { it.isFile && it.extension == "wav" }.map { it.path }.toSet())
        assertTrue(workRoot.listFiles().orEmpty().isEmpty())
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun recoveryRemovesAbandonedWorkingCopiesWithoutTouchingTheOriginalArchive() {
        edits.apply(id, 2000, AudioEditAction.DELETE_AFTER) {}
        val origin = db.editDao().origin(id)!!
        val original = File(origin.audio).readBytes()
        val workRoot = File(context.cacheDir, "audio-edits")
        val abandoned = File(workRoot, "abandoned").apply { mkdirs() }
        File(abandoned, "source.wav").writeText("Intermediate snapshot")
        File(File(abandoned, "0").apply { mkdirs() }, "clip.wav").writeText("Partial output")
        edits.recover()
        assertTrue(workRoot.listFiles().orEmpty().isEmpty())
        assertArrayEquals(original, File(origin.audio).readBytes())
        assertTrue(File(db.recordDao().getRecordById(id)!!.path).exists())
    }

    @Test fun theNextEditCleansOrphanedSnapshotsAndReusesTheExistingOriginal() {
        edits.apply(id, 2000, AudioEditAction.DELETE_AFTER) {}
        val origin = db.editDao().origin(id)!!
        val abandoned = File(context.cacheDir, "audio-edits/previous-process").apply { mkdirs() }
        File(abandoned, "source.wav").writeText("Intermediate snapshot")
        edits = LibraryEdits(context, db, SafStorage(context))
        edits.apply(id, 500, AudioEditAction.DELETE_BEFORE) {}
        assertFalse(abandoned.exists())
        assertEquals(origin, db.editDao().origin(id))
        assertEquals(1, File(temporary.root, ORIGINALS_DIRECTORY).listFiles()!!.size)
    }

    @Test fun reopeningTheDatabaseKeepsTheLinkToTheFirstOriginal() {
        val row = db.recordDao().getRecordById(id)!!
        val transcript = db.transcriptDao().get(id)!!
        db.close()
        val name = "edit-lineage-${java.util.UUID.randomUUID()}.db"
        try {
            db = Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build()
            db.recordDao().insertRecord(row); db.transcriptDao().save(transcript)
            edits = LibraryEdits(context, db, SafStorage(context))
            edits.apply(id, 2000, AudioEditAction.DELETE_AFTER) {}
            val origin = db.editDao().origin(id)!!
            db.close()
            db = Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build()
            edits = LibraryEdits(context, db, SafStorage(context))
            edits.apply(id, 500, AudioEditAction.DELETE_BEFORE) {}
            assertEquals(origin, db.editDao().origin(id))
            assertEquals(1, File(temporary.root, ORIGINALS_DIRECTORY).listFiles()!!.size)
            assertTrue(File(origin.audio).exists()); assertTrue(File(origin.text).exists())
        } finally { db.close(); context.deleteDatabase(name) }
    }
    @Test fun cancellationRollsBackNewFilesWithoutLosingAudioOrTranscript() {
        val bytes = source.readBytes()
        assertThrows(CancellationException::class.java) {
            edits.apply(id, 1500, AudioEditAction.SPLIT) { throw CancellationException() }
        }
        assertArrayEquals(bytes, source.readBytes())
        assertEquals(source.path, db.recordDao().getRecordById(id)!!.path)
        assertEquals("Оригинальный текст", TranscriptFiles(context, db).read(id))
        assertNull(db.editDao().origin(id)); assertTrue(db.editDao().jobs().isEmpty())
    }
    @Test fun cancellingAtCommitBoundaryRollsBackPreparedOutputs() {
        val bytes = source.readBytes()
        val operation = EditCancellation()
        assertThrows(CancellationException::class.java) {
            edits.apply(id, 1500, AudioEditAction.SPLIT, beforeCommit = {
                assertTrue(operation.cancel()); operation.commit()
            }) { operation.check() }
        }
        assertArrayEquals(bytes, source.readBytes())
        assertEquals(1, db.recordDao().getAllRecords().size)
        assertEquals("Оригинальный текст", TranscriptFiles(context, db).read(id))
        assertNull(db.editDao().origin(id))
        assertTrue(db.editDao().jobs().isEmpty())
        assertTrue(File(context.cacheDir, "audio-edits").listFiles().orEmpty().isEmpty())
    }
    @Test fun commitWinsOverLateCancellationAndCompletesWithoutFurtherCancellationPoints() {
        val operation = EditCancellation()
        var committed = false
        val result = edits.apply(id, 1500, AudioEditAction.DELETE_AFTER, beforeCommit = {
            operation.commit(); committed = true; assertFalse(operation.cancel())
        }) { assertFalse("Cancellation check after commit", committed); operation.check() }
        assertEquals(listOf(id), result)
        assertEquals(1500L, db.recordDao().getRecordById(id)!!.duration)
        assertTrue(source.exists())
        assertEquals(source.path, db.recordDao().getRecordById(id)!!.path)
        assertTrue(db.editDao().jobs().isEmpty())
    }

    @Test fun crashBeforeCommitRemovesOnlyReservedOutputs() {
        val partial = temporary.newFile("partial.wav").apply { writeText("Partial") }
        val untouched = temporary.newFile("user.wav").apply { writeText("Keep") }
        val job = LibraryEdits.Journal("interrupted", created = mutableListOf(LibraryEdits.Reservation(temporary.root.path, partial.name, partial.path)))
        db.editDao().save(EditJob(job.id, Gson().toJson(job)))
        edits.recover()
        assertFalse(partial.exists()); assertTrue(untouched.exists()); assertTrue(source.exists())
        assertTrue(db.editDao().jobs().isEmpty())
    }
    @Test fun crashAfterCommitFinishesRetiringTheReplacedFile() {
        val current = temporary.newFile("current.wav").apply { writeBytes(source.readBytes()) }
        db.recordDao().updateLocation(id, current.path)
        val job = LibraryEdits.Journal("committed", committed = true, retire = mutableListOf(source.path))
        db.editDao().save(EditJob(job.id, Gson().toJson(job)))
        edits.recover()
        assertFalse(source.exists()); assertTrue(current.exists())
        assertEquals(current.path, db.recordDao().getRecordById(id)!!.path)
        assertTrue(db.editDao().jobs().isEmpty())
    }
    @Test fun recoveryDoesNotDeleteAReplacedFileChangedByAnotherApplication() {
        val storage = SafStorage(context)
        val job = LibraryEdits.Journal("changed", committed = true, retire = mutableListOf(source.path),
            retireHashes = mutableMapOf(source.path to storage.digest(source.path)))
        db.editDao().save(EditJob(job.id, Gson().toJson(job)))
        source.appendText("External edit")
        edits.recover()
        assertTrue(source.exists())
        assertEquals(1, db.editDao().jobs().size)
    }
}
