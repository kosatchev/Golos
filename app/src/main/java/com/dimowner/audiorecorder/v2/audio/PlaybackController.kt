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
    val interval: PlaybackInterval? = null, val error: AppException? = null, val skipSilence: Boolean = false,
    val name: String? = null)

/** One application-scoped adapter over the existing engine, shared with the playback service. */
class PlaybackController(private val engine: PlayerContractNew.Player) : PlayerContractNew.Player by engine {
    private val queueState = MutableStateFlow(PlaybackQueue())
    val queue = queueState.asStateFlow()
    internal data class QueueStart(val token: String, val queue: PlaybackQueue, val index: Int, val direction: Int, val wasPlaying: Boolean) {
        val item get() = queue.items[index]
    }
    private val startGuard = Any()
    private var pendingStart: String? = null
    private var pendingQueue: QueueStart? = null
    private fun invalidateStart() { pendingStart = null; pendingQueue = null }
    private fun revokeQueueTransport() {
        val ended = pendingQueue != null && !engine.isPlaying() && !engine.isPaused()
        invalidateStart()
        // A natural-end callback is holding the service open while the next ID is resolved.
        // If a transport command cancels that lookup, publish the terminal event as well.
        if (ended) engine.stop()
    }
    fun installQueue(items: List<PlaybackQueueItem>) = synchronized(startGuard) {
        invalidateStart()
        queueState.value = PlaybackQueue(items.distinctBy { it.id }.toList())
    }
    fun clearQueue() = synchronized(startGuard) { invalidateStart(); queueState.value = PlaybackQueue() }
    /** Detach the queue without restarting its audible file or revoking that file's initial start. */
    fun detachQueue() = synchronized(startGuard) {
        val pending = pendingQueue
        val resume = pending?.wasPlaying == true && engine.isPaused()
        val ended = pending != null && !engine.isPlaying() && !engine.isPaused()
        if (pending != null) invalidateStart()
        queueState.value = PlaybackQueue()
        if (resume) engine.unpause() else if (ended) engine.stop()
    }
    internal fun prepareQueueStep(direction: Int): QueueStart? = synchronized(startGuard) {
        require(direction == -1 || direction == 1)
        val queue = queueState.value
        val previous = pendingQueue?.takeIf { current(it) }
        val index = (previous?.index ?: queue.index) + direction
        if (index !in queue.items.indices) return null
        val token = java.util.UUID.randomUUID().toString()
        val request = QueueStart(token, queue, index, direction, previous?.wasPlaying ?: engine.isPlaying())
        pendingStart = token; pendingQueue = request
        // Pause preparation too, without revoking this request via the public pause command.
        engine.pause()
        request
    }
    private fun current(request: QueueStart) = pendingStart == request.token &&
        pendingQueue === request && queueState.value === request.queue
    internal fun skipQueueItem(request: QueueStart): QueueStart? = synchronized(startGuard) {
        if (!current(request)) return null
        val index = request.index + request.direction
        if (index !in request.queue.items.indices) return null
        request.copy(index = index).also { pendingQueue = it }
    }
    internal fun startQueueItem(request: QueueStart, item: PlaybackQueueItem, start: () -> Unit): Boolean = synchronized(startGuard) {
        if (!current(request) || item.id != request.item.id) return false
        invalidateStart()
        val items = request.queue.items.toMutableList().apply { this[request.index] = item }
        queueState.value = request.queue.copy(items = items.toList(), index = request.index)
        start()
        true
    }
    internal fun finishQueue(request: QueueStart): Boolean = synchronized(startGuard) {
        if (!current(request)) return false
        clearQueue(); engine.stop()
        true
    }
    fun prepareStart(): String = synchronized(startGuard) {
        pendingQueue = null
        java.util.UUID.randomUUID().toString().also { pendingStart = it }
    }
    fun startIfCurrent(request: String?, start: () -> Unit): Boolean = synchronized(startGuard) {
        if (request == null || pendingStart != request) return false
        invalidateStart()
        start()
        true
    }
    fun relocateSource(oldPath: String, newPath: String, name: String) = synchronized(startGuard) {
        if (mutable.value.path != oldPath) return@synchronized
        engine.relocateSource(oldPath, newPath)
        mutable.update { it.copy(path = newPath, name = name,
            interval = it.interval?.let { bounds -> if (bounds.path == oldPath) bounds.copy(path = newPath) else bounds }) }
        // Pending transitions own their queue snapshot; their stable ID resolver refreshes paths.
        if (pendingQueue == null) queueState.value = queueState.value.let { queue ->
            queue.copy(items = queue.items.map { if (it.path == oldPath) it.copy(path = newPath, name = name) else it })
        }
    }
    override fun stop() = synchronized(startGuard) { invalidateStart(); engine.stop() }
    override fun pause() = synchronized(startGuard) { revokeQueueTransport(); engine.pause() }
    override fun unpause() = synchronized(startGuard) { revokeQueueTransport(); engine.unpause() }
    override fun seek(mills: Long) = synchronized(startGuard) {
        if (pendingQueue != null) revokeQueueTransport()
        engine.seek(mills)
    }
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
            invalidateStart()
            if (queueState.value.current?.path != filePath) clearQueue()
            mutable.update { it.copy(path = filePath, position = 0, error = null, name = null) }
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
        synchronized(startGuard) { invalidateStart() }
        engine.removePlayerCallback(observer)
        engine.release()
        clearQueue()
        mutable.value = PlayerSnapshot()
    }
}
