package com.dimowner.audiorecorder.v2.library

import android.content.Context
import com.dimowner.audiorecorder.data.PrefsImpl
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Read the original migration flag through its owning preferences implementation. */
class LibraryMigrationStatus @Inject constructor(@ApplicationContext private val context: Context) {
    fun complete(): Boolean = PrefsImpl.getInstance(context).isDatabaseMigratedToRoom
}

class LibraryMigrationPending : IllegalStateException()
