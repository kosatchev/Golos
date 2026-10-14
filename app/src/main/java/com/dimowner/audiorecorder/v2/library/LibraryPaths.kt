package com.dimowner.audiorecorder.v2.library

import android.content.Context
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LibraryEntryPoint {
    fun library(): LibraryRepository
}

/** Reads an immutable snapshot; safe on the player/main thread without Room or file I/O. */
object LibraryPaths {
    @JvmStatic fun resolve(context: Context, path: String): String = try {
        EntryPointAccessors.fromApplication(context.applicationContext, LibraryEntryPoint::class.java)
            .library().snapshot.value.playbackLocation(path)
    } catch (_: IllegalStateException) { path
    } catch (_: ClassCastException) { path }
}

fun LibrarySnapshot.playbackLocation(path: String): String {
    val entry = entries.values.firstOrNull { it.documentUri == path } ?: return path
    return if (entry.state == LibraryEntry.READY && entry.sourcePath.isNotEmpty() &&
        (entry.error.isNotEmpty() || !entry.available)) entry.sourcePath else path
}
