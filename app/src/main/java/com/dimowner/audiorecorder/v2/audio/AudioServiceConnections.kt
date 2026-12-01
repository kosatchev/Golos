package com.dimowner.audiorecorder.v2.audio

import android.content.Context
import android.content.Intent
import com.dimowner.audiorecorder.v2.audio.WaveformDecodeService
import com.dimowner.audiorecorder.v2.audio.WaveformDecodeServiceListener
import com.dimowner.audiorecorder.audio.player.AudioPlaybackService

/** UI observation owns bindings; the foreground services own the actual audio work. */
class AudioServiceConnections(
    context: Context,
    onRecordingConnected: (AudioRecordingService) -> Unit,
    onRecordingDisconnected: () -> Unit,
    onDecodeProcessing: (Boolean) -> Unit,
    onDecoded: (Long, IntArray) -> Unit,
) : AutoCloseable {
    private var closed = false
    private var decodeGeneration = 0L
    private val recorder = ServiceBinding(context, Intent(context, AudioRecordingService::class.java),
        { (it as? AudioRecordingService.ServiceBinder)?.getService() },
        connected = onRecordingConnected, disconnected = { onRecordingDisconnected() })
    private val player = ServiceBinding(context, Intent(context, AudioPlaybackService::class.java),
        { (it as? AudioPlaybackService.ServiceBinder)?.getService() })
    private val decoder = ServiceBinding(context, Intent(context, WaveformDecodeService::class.java),
        { (it as? WaveformDecodeService.LocalBinder)?.getService() },
        connected = { service ->
            val generation = ++decodeGeneration
            service.setDecodeListener(object : WaveformDecodeServiceListener {
                override fun onStartProcessing() {
                    if (!closed && generation == decodeGeneration) onDecodeProcessing(true)
                }
                override fun onFinishProcessing(recordId: Long, decodedData: IntArray) {
                    if (closed || generation != decodeGeneration) return
                    onDecodeProcessing(false)
                    onDecoded(recordId, decodedData)
                }
            })
        }, disconnected = { service ->
            decodeGeneration++
            service?.setDecodeListener(null)
            if (!closed) onDecodeProcessing(false)
        })
    val recording: AudioRecordingService? get() = recorder.service
    val playback: AudioPlaybackService? get() = player.service
    fun bindAudio() { player.bind(); recorder.bind() }
    fun bindDecoder() = decoder.bind()
    fun isDecoding(recordId: Long): Boolean = decoder.service?.hasPendingDecode(recordId) == true
    override fun close() {
        if (closed) return
        closed = true
        player.close()
        recorder.close()
        decoder.close()
    }
}
