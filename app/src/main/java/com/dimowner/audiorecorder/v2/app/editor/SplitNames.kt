package com.dimowner.audiorecorder.v2.app.editor

import com.dimowner.audiorecorder.v2.library.SafStorage

internal fun splitOutputExtension(format: String): String = when (format.lowercase()) {
    "m4a", "mp4", "aac" -> "m4a"
    "3gp", "3gpp", "amr", "awb" -> "3gp"
    else -> "wav"
}

internal fun proposedSplitNames(name: String, extension: String) = listOf("$name — 1.$extension", "$name — 2.$extension")

internal fun validSplitNames(names: List<String>, extension: String): Boolean = names.size == 2 &&
    names.all { SafStorage.validName(it) && it.toByteArray(Charsets.UTF_8).size <= 240 &&
        it.endsWith(".$extension", ignoreCase = true) && it.substringBeforeLast('.').isNotBlank() } &&
    !names[0].equals(names[1], ignoreCase = true)
