package com.dimowner.audiorecorder.v2.audio

import android.content.*
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.dimowner.audiorecorder.v2.data.room.*
import com.dimowner.audiorecorder.v2.editing.WaveFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Three real Android decoder jobs must finish before their service-owned queue is released. */
class WaveformQueueInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun severalQueuedWavFilesAllPersistTheirWaveforms() = runBlocking(Dispatchers.IO) {
        compose.setContent { Text("Waveform queue test") }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = AppDatabase.getDatabase(context)
        val directory = File(context.cacheDir, "waveform-queue-test-${UUID.randomUUID()}").apply { mkdirs() }
        val ids = mutableListOf<Long>()
        val connected = CountDownLatch(1)
        val finished = CountDownLatch(3)
        var decoder: WaveformDecodeService? = null
        val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val service = (binder as WaveformDecodeService.LocalBinder).getService()
                decoder = service
                service.setDecodeListener(object : WaveformDecodeServiceListener {
                    override fun onStartProcessing() {}
                    override fun onFinishProcessing(recordId: Long, decodedData: IntArray) {
                        if (recordId in ids && seen.add(recordId)) finished.countDown()
                    }
                })
                connected.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        var bound = false
        try {
            val durations = listOf(1200L, 24_000L, 24_000L)
            repeat(3) { index ->
                val file = File(directory, "$index.wav")
                RandomAccessFile(file, "rw").use { output ->
                    WaveFile.header(output, WaveFile.pcmFormat(8000, 1), durations[index] * 16)
                    repeat((durations[index] * 8).toInt()) { sample -> output.writeShort(java.lang.Short.reverseBytes((sample % 1000).toShort()).toInt()) }
                }
                ids += db.recordDao().insertRecord(RecordEntity(name = "queue-$index", duration = durations[index],
                    created = 1, added = 1, removed = Long.MAX_VALUE, path = file.path, format = "wav",
                    size = file.length(), sampleRate = 8000, channelCount = 1, bitrate = 128000,
                    isBookmarked = false, isWaveformProcessed = false, isMovedToRecycle = false, amps = intArrayOf()))
            }
            bound = context.bindService(Intent(context, WaveformDecodeService::class.java), connection, Context.BIND_AUTO_CREATE)
            assertTrue(bound); assertTrue(connected.await(10, TimeUnit.SECONDS))
            ids.forEachIndexed { index, id -> WaveformDecodeService.request(context, id, File(directory, "$index.wav").path, durations[index]) }
            context.unbindService(connection)
            bound = false // Closing UI observation must not end the started foreground jobs.
            assertTrue("Not all queued decodes finished", finished.await(30, TimeUnit.SECONDS))
            ids.forEach { id ->
                val record = db.recordDao().getRecordById(id)!!
                assertTrue(record.isWaveformProcessed)
                assertTrue(record.amps.isNotEmpty())
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { decoder?.setDecodeListener(null) }
            if (bound) context.unbindService(connection)
            ids.forEach { db.recordDao().deleteRecordById(it) }
            directory.deleteRecursively()
        }
    }
}
