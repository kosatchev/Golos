package com.dimowner.audiorecorder.v2.editing

import org.mp4parser.IsoFile
import org.mp4parser.PropertyBoxParserImpl
import org.mp4parser.boxes.iso14496.part12.EditBox
import org.mp4parser.boxes.iso14496.part12.EditListBox
import org.mp4parser.boxes.iso14496.part12.TrackBox
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.util.Properties

/** A single audio edit list trims encoder priming and tail padding without moving any mdat bytes. */
internal object Mp4AudioTiming {
    // The library's default parser uses the system class loader, which cannot see APK resources.
    private val boxMappings by lazy {
        Properties().apply {
            requireNotNull(PropertyBoxParserImpl::class.java.getResourceAsStream("/isoparser2-default.properties")) {
                "MP4 box mappings unavailable"
            }.use { load(it) }
        }
    }
    fun trim(file: File, delayFrames: Long, frames: Long, rate: Int) {
        require(delayFrames >= 0 && frames > 0 && rate > 0)
        RandomAccessFile(file, "rw").use { io ->
            var at = 0L
            while (at + 8 <= io.length()) {
                io.seek(at)
                val shortSize = io.readInt().toLong() and 0xffffffffL
                val type = ByteArray(4).also(io::readFully).toString(Charsets.US_ASCII)
                val size = if (shortSize == 1L) io.readLong() else if (shortSize == 0L) io.length() - at else shortSize
                require(size >= 8 && at + size <= io.length())
                if (type == "moov") {
                    require(size <= 32 * 1024 * 1024)
                    io.seek(at)
                    val bytes = ByteArray(size.toInt()).also(io::readFully)
                    val updated = rewrite(bytes, delayFrames, frames, rate)
                    // Append first. If this disposable staging file is interrupted, it is never published.
                    io.seek(io.length()); io.write(updated); io.fd.sync()
                    io.seek(at + 4); io.writeBytes("free"); io.fd.sync()
                    return
                }
                at += size
            }
            error("Audio movie metadata unavailable")
        }
    }
    internal fun rewrite(bytes: ByteArray, delayFrames: Long, frames: Long, rate: Int): ByteArray {
        IsoFile(Channels.newChannel(ByteArrayInputStream(bytes)), PropertyBoxParserImpl(boxMappings)).use { iso ->
            val movie = requireNotNull(iso.movieBox)
            val tracks = movie.getBoxes(TrackBox::class.java)
            require(tracks.size == 1 && tracks.single().mediaBox.handlerBox.handlerType == "soun")
            val track = tracks.single()
            val movieTicks = (frames * movie.movieHeaderBox.timescale + rate / 2) / rate
            val mediaTicks = (delayFrames * track.mediaBox.mediaHeaderBox.timescale + rate / 2) / rate
            // Android derives track duration from mdhd and then subtracts the edit's media time.
            // Leaving the encoder's truncated/padded mdhd duration shortens the audible timeline.
            val media = track.mediaBox.mediaHeaderBox
            media.duration = mediaTicks + (frames * media.timescale + rate / 2) / rate
            if (media.duration > 0xffffffffL) media.version = 1
            movie.movieHeaderBox.duration = movieTicks
            track.trackHeaderBox.duration = movieTicks
            val list = EditListBox().apply {
                version = 1
                entries = listOf(EditListBox.Entry(this, movieTicks, mediaTicks, 1.0))
            }
            val edit = EditBox().apply { addBox(list) }
            track.boxes = track.boxes.filterNot { it.type == "edts" } + edit
            return ByteArrayOutputStream().also { movie.getBox(Channels.newChannel(it)) }.toByteArray()
        }
    }
}
