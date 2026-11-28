package com.dimowner.audiorecorder.v2.app.editor

import android.os.Bundle
import com.dimowner.audiorecorder.v2.audio.PlaybackInterval
import com.dimowner.audiorecorder.v2.data.model.PlaybackSpeed
import com.dimowner.audiorecorder.v2.transcription.TranscriptInteractionSnapshot

/** Transfer by stable record identity: recording finalization may move/rename its path. */
data class PlayerEditorSession(val recordId: Long, val path: String, val duration: Long, val position: Long,
    val a: Long? = null, val b: Long? = null, val repeat: Boolean = false, val zoom: Float = 0f,
    val speed: PlaybackSpeed = PlaybackSpeed.NORMAL,
    val transcript: TranscriptInteractionSnapshot = TranscriptInteractionSnapshot()) {
    fun interval(actualPath: String, actualDuration: Long): PlaybackInterval? {
        if (duration != actualDuration || actualDuration <= 0) return null
        return try { PlaybackInterval(actualPath, actualDuration, a, b, repeat) } catch (_: IllegalArgumentException) { null }
    }
    fun toBundle() = Bundle().apply {
        putLong("id", recordId); putString("path", path); putLong("duration", duration); putLong("position", position)
        a?.let { putLong("a", it) }; b?.let { putLong("b", it) }; putBoolean("repeat", repeat)
        putFloat("zoom", zoom); putString("speed", speed.name); putBundle("transcript", transcript.toBundle())
    }
    companion object {
        const val KEY = "playerEditorSession"
        fun fromBundle(bundle: Bundle?): PlayerEditorSession? {
            if (bundle == null) return null
            val path = bundle.getString("path") ?: return null
            return PlayerEditorSession(bundle.getLong("id", -1), path, bundle.getLong("duration"), bundle.getLong("position"),
                if (bundle.containsKey("a")) bundle.getLong("a") else null,
                if (bundle.containsKey("b")) bundle.getLong("b") else null,
                bundle.getBoolean("repeat"), bundle.getFloat("zoom"),
                bundle.getString("speed")?.let { runCatching { PlaybackSpeed.valueOf(it) }.getOrNull() } ?: PlaybackSpeed.NORMAL,
                TranscriptInteractionSnapshot.fromBundle(bundle.getBundle("transcript")))
        }
    }
}
