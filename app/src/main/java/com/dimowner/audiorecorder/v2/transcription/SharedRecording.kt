package com.dimowner.audiorecorder.v2.transcription

import android.content.Context

fun isSharedRecording(path: String, privateDirectories: List<String>): Boolean {
    if (path.startsWith("content://")) return true
    val file = path.removePrefix("file://")
    if (!file.startsWith('/')) return false
    return privateDirectories.none { root -> file == root.trimEnd('/') || file.startsWith(root.trimEnd('/') + "/") }
}

fun privateRecordingDirectories(context: Context): List<String> = listOf(
    context.filesDir.absolutePath, context.cacheDir.absolutePath,
) + context.getExternalFilesDirs(null).mapNotNull { it?.absolutePath } + context.externalCacheDirs.mapNotNull { it?.absolutePath }
