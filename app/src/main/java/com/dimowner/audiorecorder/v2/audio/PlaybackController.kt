package com.dimowner.audiorecorder.v2.audio

import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.audio.player.PlayerState
import com.dimowner.audiorecorder.audio.player.MIN_PLAYBACK_SPEED
import com.dimowner.audiorecorder.audio.player.MAX_PLAYBACK_SPEED
import com.dimowner.audiorecorder.exception.AppException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class PlaybackQueueItem(val id: Long, val path: String, val name: String, val duration: Long)
data class PlaybackQueue(val items: List<PlaybackQueueItem> = emptyList(), val index: Int = 0) {
    val current get() = items.getOrNull(index)
    val counter get() = if (items.isNotEmpty()) "${index + 1}/${items.size}" else ""
}

data class PlayerSnapshot(val path: String = "", val position: Long = 0,
    val status: PlayerState = PlayerState.STOPPED, val speed: Float = 1f,
    val interval: PlaybackInterval? = null, val error: AppException? = null, val skipSilence: Boolean = false)

/** One application-scoped adapter over the existing engine, shared with the playback service. */
class PlaybackController(private val engine: PlayerContractNew.Player) : PlayerContractNew.Player by engine {
    private val queueState = MutableStateFlow(PlaybackQueue())
    val queue = queueState.asStateFlow()
    fun installQueue(items: List<PlaybackQueueItem>) {
        queueState.value = PlaybackQueue(items.distinctBy { it.id }.toList())
    }
    fun clearQueue() { queueState.value = PlaybackQueue() }
    fun queueStep(direction: Int): PlaybackQueueItem? {
        val before = queueState.value
        val next = before.index + direction
        val item = before.items.getOrNull(next) ?: return null
        queueState.value = before.copy(index = next)
        return item
    }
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
    private val mutable = MutableStateFlow(PlayerSnapshot(speed = engine.getPlaybackSpeed(), skipSilence = engine.getSkipSilenceEnabled()))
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
            if (queueState.value.current?.path != filePath) clearQueue()
            mutable.update { it.copy(path = filePath, position = 0, error = null) }
            engine.play(filePath)
        }
    }
    override fun setPlaybackSpeed(speed: Float) {
        engine.setPlaybackSpeed(speed)
        mutable.update { it.copy(speed = speed.coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED)) }
    }
    override fun setSkipSilenceEnabled(enabled: Boolean) {
        engine.setSkipSilenceEnabled(enabled)
        mutable.update { it.copy(skipSilence = enabled) }
    }
    override fun setPlaybackInterval(interval: PlaybackInterval?) {
        engine.setPlaybackInterval(interval)
        mutable.update { it.copy(interval = engine.getPlaybackInterval()) }
    }
    override fun release() {
        synchronized(startGuard) { pendingStart = null }
        engine.removePlayerCallback(observer)
        engine.release()
        clearQueue()
        mutable.value = PlayerSnapshot()
    }
}
