package com.dimowner.audiorecorder.v2.editing

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class WaveInfo(val format: ByteArray, val dataOffset: Long, val dataBytes: Long, val rate: Int, val channels: Int, val frameBytes: Int) {
    val duration get() = if (dataBytes < frameBytes) 0L else (dataBytes / frameBytes * 1000 / rate).coerceAtLeast(1)
}

object WaveFile {
    private fun RandomAccessFile.uint() = Integer.reverseBytes(readInt()).toLong() and 0xffffffffL
    fun inspect(file: File): WaveInfo? = RandomAccessFile(file, "r").use { input ->
        if (input.length() < 12 || input.readInt() != 0x52494646) return null
        input.uint()
        if (input.readInt() != 0x57415645) return null
        var format: ByteArray? = null
        var data = 0L; var size = 0L
        while (input.filePointer + 8 <= input.length()) {
            val id = input.readInt(); val bytes = input.uint(); val start = input.filePointer
            if (bytes > input.length() - start) throw IOException("Truncated WAVE")
            when (id) {
                0x666d7420 -> {
                    require(bytes in 16..65536)
                    format = ByteArray(bytes.toInt()).also(input::readFully)
                }
                0x64617461 -> { data = start; size = bytes }
            }
            input.seek(start + bytes + (bytes and 1))
        }
        val fmt = format ?: throw IOException("No WAVE format")
        val fields = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
        val type = fields.short.toInt() and 65535
        require(type in listOf(1, 3, 65534)) { "Unsupported WAVE encoding" }
        val channels = fields.short.toInt() and 65535
        val rate = fields.int
        fields.int
        val frame = fields.short.toInt() and 65535
        require(channels > 0 && rate > 0 && frame > 0 && data > 0)
        WaveInfo(fmt, data, size - size % frame, rate, channels, frame)
    }

    fun cut(source: File, target: File, info: WaveInfo, startMs: Long, endMs: Long, check: () -> Unit) {
        val frames = info.dataBytes / info.frameBytes
        val first = (startMs * info.rate / 1000).coerceIn(0, frames)
        val last = if (endMs >= info.duration) frames else (endMs * info.rate / 1000).coerceIn(first, frames)
        val bytes = (last - first) * info.frameBytes
        require(bytes > 0)
        RandomAccessFile(source, "r").use { input -> RandomAccessFile(target, "rw").use { output ->
            output.setLength(0); header(output, info.format, bytes)
            input.seek(info.dataOffset + first * info.frameBytes)
            val buffer = ByteArray(64 * 1024)
            var left = bytes
            while (left > 0) {
                check(); val count = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (count < 0) throw IOException("Truncated audio")
                output.write(buffer, 0, count); left -= count
            }
            if (bytes and 1L != 0L) output.write(0)
            output.fd.sync()
        } }
    }

    fun pcmFormat(rate: Int, channels: Int): ByteArray = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        .putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2)
        .putShort((channels * 2).toShort()).putShort(16).array()

    fun header(output: RandomAccessFile, format: ByteArray, dataBytes: Long) {
        val size = 4L + 8 + format.size + (format.size and 1) + 8 + dataBytes + (dataBytes and 1)
        require(size <= 0xffffffffL) { "WAVE exceeds 4 GiB" }
        output.seek(0)
        output.writeBytes("RIFF"); output.writeInt(Integer.reverseBytes(size.toInt())); output.writeBytes("WAVEfmt ")
        output.writeInt(Integer.reverseBytes(format.size)); output.write(format)
        if (format.size and 1 != 0) output.write(0)
        output.writeBytes("data"); output.writeInt(Integer.reverseBytes(dataBytes.toInt()))
    }
}
