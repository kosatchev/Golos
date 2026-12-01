package com.dimowner.audiorecorder.v2.data.model

const val MAX_RECORDING_NAME_LENGTH = 100
// File creation may append a numeric collision suffix. Keep that within the library's 240-byte limit.
const val MAX_RECORDING_NAME_BYTES = 220

/** Keep the suffix intact and leave room for the audio extension and its document. */
fun safeRecordingName(raw: String, suffix: String = ""): String {
    val sanitized = raw.map { if (it == '/' || it == '\\' || it == ':' || it.code < 32) '_' else it }
        .joinToString("").trim().takeUnless { it.isEmpty() || it == "." || it == ".." } ?: "Record"
    val byteLimit = MAX_RECORDING_NAME_BYTES - suffix.toByteArray(Charsets.UTF_8).size
    val lengthLimit = MAX_RECORDING_NAME_LENGTH - suffix.length
    require(byteLimit > 0 && lengthLimit > 0)
    var end = 0
    var bytes = 0
    while (end < sanitized.length) {
        val codePoint = sanitized.codePointAt(end)
        val next = end + Character.charCount(codePoint)
        val width = when {
            codePoint <= 0x7f -> 1
            codePoint <= 0x7ff -> 2
            codePoint <= 0xffff -> 3
            else -> 4
        }
        if (next > lengthLimit || bytes + width > byteLimit) break
        end = next
        bytes += width
    }
    return sanitized.substring(0, end).trimEnd() + suffix
}
