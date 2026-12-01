package com.dimowner.audiorecorder.v2.audio

import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.audio.player.PlayerState
import com.dimowner.audiorecorder.audio.player.MIN_PLAYBACK_SPEED
import com.dimowner.audiorecorder.audio.player.MAX_PLAYBACK_SPEED
import com.dimowner.audiorecorder.exception.AppException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class PlayerSnapshot(val path: String = "", val position: Long = 0,
    val status: PlayerState = PlayerState.STOPPED, val speed: Float = 1f,
    val interval: PlaybackInterval? = null, val error: AppException? = null)

/** One application-scoped adapter over the existing engine, shared with the playback service. */
class PlaybackController(private val engine: PlayerContractNew.Player) : PlayerContractNew.Player by engine {
    private val startGuard = Any()
    private var pendingStart: String? = null
    fun prepareStart(): String = synchronized(startGuard) {
        java.util.UUID.randomUUID().toString().also { pendingStart = it }
    }
    fun startIfCurrent(request: String?, start: () -> Unit): Boolean = synchronized(startGuard) {
        if (request == null || pendingStart != request) return false
        pendingStart = null
        start()
        true
    }
    override fun stop() = synchronized(startGuard) { pendingStart = null; engine.stop() }
    override fun pause() = synchronized(startGuard) { pendingStart = null; engine.pause() }
    private val mutable = MutableStateFlow(PlayerSnapshot(speed = engine.getPlaybackSpeed()))
    val snapshot = mutable.asStateFlow()
    private val observer = object : PlayerContractNew.PlayerCallback {
        override fun onStartPlay() { mutable.update { it.copy(status = PlayerState.PLAYING, error = null) } }
        override fun onPausePlay() { mutable.update { it.copy(status = PlayerState.PAUSED) } }
        override fun onStopPlay() { mutable.update { it.copy(status = PlayerState.STOPPED, position = 0) } }
        override fun onPlayProgress(mills: Long) { mutable.update { it.copy(position = mills, status = PlayerState.PLAYING) } }
        override fun onSeek(mills: Long) { mutable.update { it.copy(position = mills) } }
        override fun onError(throwable: AppException) {
            mutable.update { it.copy(status = PlayerState.STOPPED, error = throwable) }
        }
    }
    init { engine.addPlayerCallback(observer) }
    override fun play(filePath: String) {
        synchronized(startGuard) {
            pendingStart = null
            mutable.update { it.copy(path = filePath, position = 0, error = null) }
            engine.play(filePath)
        }
    }
    override fun setPlaybackSpeed(speed: Float) {
        engine.setPlaybackSpeed(speed)
        mutable.update { it.copy(speed = speed.coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED)) }
    }
    override fun setPlaybackInterval(interval: PlaybackInterval?) {
        engine.setPlaybackInterval(interval)
        mutable.update { it.copy(interval = engine.getPlaybackInterval()) }
    }
    override fun release() {
        synchronized(startGuard) { pendingStart = null }
        engine.removePlayerCallback(observer)
        engine.release()
        mutable.value = PlayerSnapshot()
    }
}
