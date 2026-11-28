package com.dimowner.audiorecorder.v2.editing

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mp4parser.IsoFile
import org.mp4parser.boxes.iso14496.part12.EditBox
import org.mp4parser.boxes.iso14496.part12.EditListBox
import org.mp4parser.boxes.iso14496.part12.TrackBox
import java.io.File
import java.nio.ByteBuffer

class Mp4AudioTimingTest {
    @get:Rule val temporary = TemporaryFolder()
    @Test fun primingAndPaddingAreTrimmedWithoutMovingOrReencodingAnyAudio() {
        val bytes = javaClass.getResourceAsStream("/audio-edits/tone.m4a")!!.use { it.readBytes() }
        val file = temporary.newFile("output.m4a").apply { writeBytes(bytes) }
        val mdat = boxes(bytes).single { it.first == "mdat" }.second
        Mp4AudioTiming.trim(file, 2048, 3200, 16000)
        val updated = file.readBytes()
        assertArrayEquals(bytes.copyOfRange(mdat.first, mdat.last + 1), updated.copyOfRange(mdat.first, mdat.last + 1))
        assertEquals(1, boxes(updated).count { it.first == "moov" })
        assertTrue(boxes(updated).any { it.first == "free" })
        IsoFile(file).use { iso ->
            val movie = iso.movieBox
            val track = movie.getBoxes(TrackBox::class.java).single()
            val list = track.getBoxes(EditBox::class.java).single().getBoxes(EditListBox::class.java).single()
            val entry = list.entries.single()
            assertEquals(2048L, entry.mediaTime)
            assertEquals(movie.movieHeaderBox.timescale / 5, entry.segmentDuration)
            assertEquals(entry.segmentDuration, track.trackHeaderBox.duration)
            assertEquals(entry.segmentDuration, movie.movieHeaderBox.duration)
            val media = track.mediaBox.mediaHeaderBox
            assertEquals(5248 * media.timescale / 16000, media.duration)
        }
        val once = file.readBytes()
        Mp4AudioTiming.trim(file, 1024, 1600, 16000)
        val twice = file.readBytes()
        assertArrayEquals(once.copyOfRange(mdat.first, mdat.last + 1), twice.copyOfRange(mdat.first, mdat.last + 1))
        assertEquals(1, boxes(twice).count { it.first == "moov" })
    }
    private fun boxes(bytes: ByteArray): List<Pair<String, IntRange>> {
        val buffer = ByteBuffer.wrap(bytes)
        val result = mutableListOf<Pair<String, IntRange>>()
        while (buffer.remaining() >= 8) {
            val start = buffer.position(); val size = buffer.int
            val type = ByteArray(4).also(buffer::get).toString(Charsets.US_ASCII)
            require(size >= 8)
            result += type to (start until start + size)
            buffer.position(start + size)
        }
        return result
    }
}
