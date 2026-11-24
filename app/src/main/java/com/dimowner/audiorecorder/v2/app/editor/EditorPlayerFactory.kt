package com.dimowner.audiorecorder.v2.app.editor

import android.content.Context
import androidx.media3.exoplayer.ExoPlayer
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

class EditorPlayerFactory @Inject constructor(@ApplicationContext private val context: Context) {
    fun create(): ExoPlayer = ExoPlayer.Builder(context).build()
}
