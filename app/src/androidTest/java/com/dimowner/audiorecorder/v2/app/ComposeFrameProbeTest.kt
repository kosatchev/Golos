package com.dimowner.audiorecorder.v2.app

import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.dimowner.audiorecorder.AppConstants
import com.dimowner.audiorecorder.AppConstantsV2
import com.dimowner.audiorecorder.v2.app.components.*
import com.dimowner.audiorecorder.v2.app.home.*
import com.dimowner.audiorecorder.v2.app.records.*
import com.dimowner.audiorecorder.v2.theme.AppTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Diagnostic measurements, not a benchmark threshold or a claimed before/after speed-up. */
class ComposeFrameProbeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun measure(label: String, action: () -> Unit) {
        val thread = HandlerThread("golos-frame-probe").apply { start() }
        val handler = Handler(thread.looper)
        val frames = Collections.synchronizedList(mutableListOf<Long>())
        val layoutDraw = Collections.synchronizedList(mutableListOf<Long>())
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            frames += metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            layoutDraw += metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) + metrics.getMetric(FrameMetrics.DRAW_DURATION)
        }
        val started = android.os.SystemClock.elapsedRealtimeNanos()
        val allocated = Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull() ?: 0L
        compose.runOnUiThread { compose.activity.window.addOnFrameMetricsAvailableListener(listener, handler) }
        try {
            action()
            compose.waitForIdle()
            // The test clock drives recomposition; let the real RenderThread finish its frame.
            android.os.SystemClock.sleep(120)
        } finally {
            compose.runOnUiThread { compose.activity.window.removeOnFrameMetricsAvailableListener(listener) }
            val drained = CountDownLatch(1)
            handler.post { drained.countDown() }
            assertTrue(drained.await(5, TimeUnit.SECONDS))
            thread.quitSafely()
        }
        fun percentile(values: List<Long>, fraction: Double): Double {
            val sorted = synchronized(values) { values.sorted() }
            return if (sorted.isEmpty()) 0.0 else sorted[((sorted.size - 1) * fraction).toInt()] / 1_000_000.0
        }
        assertTrue("No hardware frame metrics", frames.isNotEmpty())
        val report = JSONObject().put("scenario", label).put("frames", frames.size)
            .put("elapsed_ms", (android.os.SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0)
            .put("total_p50_ms", percentile(frames, 0.5)).put("total_p95_ms", percentile(frames, 0.95))
            .put("layout_draw_p95_ms", percentile(layoutDraw, 0.95))
            .put("allocated_bytes", (Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull() ?: allocated) - allocated)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.cacheDir, "golos-frame-probe.jsonl").appendText(report.toString() + "\n")
        android.util.Log.i("GolosFrameProbe", report.toString())
    }
    @Test fun liveWaveformAt100HzAcrossTheShortRecordBoundary() {
        val state = mutableStateOf(HomeScreenState(bottomBarState = BottomBarState.RECORDING,
            isShowWaveform = true, recordName = "Synthetic waveform"))
        val events = MutableSharedFlow<HomeScreenEvent?>()
        compose.setContent { AppTheme(darkTheme = false) { HomeScreen({}, {}, {}, {}, state.value, events, {}) } }
        val width = compose.activity.resources.displayMetrics.widthPixels.toFloat()
        val pxPerSample = width * AppConstantsV2.DEFAULT_WIDTH_SCALE / AppConstantsV2.SHORT_RECORD * AppConstants.RECORDING_VISUALIZATION_INTERVAL_NEW
        val window = ((width / 2) / pxPerSample).toInt() + 5
        repeat(3) { repetition ->
            measure("live-100hz-${repetition + 1}") {
                val done = CountDownLatch(1)
                var tick = 0
                val main = Handler(compose.activity.mainLooper)
                val update = object : Runnable {
                    override fun run() {
                        val duration = 15_000L + tick * 10L
                        val samples = (duration / 10).toInt()
                        state.value = state.value.copy(time = com.dimowner.audiorecorder.util.TimeUtils.formatTimeIntervalHourMinSec2(duration),
                            waveformState = WaveformState(durationMills = duration,
                            progressMills = duration, waveformData = IntArray(window) { ((it + tick) * 97) % 24_000 },
                            isRecording = true, widthScale = calculateScale(mills = duration, defaultWidthScale = AppConstantsV2.DEFAULT_WIDTH_SCALE),
                            durationSample = samples, waveformDataOffset = samples - window, gridStepMills = AppConstantsV2.RECORDING_GRID_STEP))
                        if (++tick < 500) main.postDelayed(this, 10) else done.countDown()
                    }
                }
                compose.runOnUiThread { main.post(update) }
                try {
                    val deadline = android.os.SystemClock.elapsedRealtime() + 20_000
                    while (done.count > 0 && android.os.SystemClock.elapsedRealtime() < deadline) {
                        compose.mainClock.advanceTimeByFrame()
                        android.os.SystemClock.sleep(16)
                    }
                    assertTrue(done.await(1, TimeUnit.SECONDS))
                } finally { main.removeCallbacks(update) }
                assertEquals(500, tick)
            }
        }
    }
    @Test fun scrollingAThousandRowsKeepsRenderingBounded() {
        val state = RecordsScreenState(recordsMap = mapOf("Samples" to (1..1000).map { id ->
            RecordListItem(id.toLong(), "Recording $id", "wav, 8 kHz", "00:30", id.toLong(), false,
                format = "wav", path = "/synthetic/$id.wav", durationMills = 30_000)
        }))
        compose.setContent { AppTheme(darkTheme = false) {
            RecordsScreen({}, {}, {}, {}, state, null, {}, PlayerUiState(), {})
        } }
        compose.waitForIdle()
        repeat(3) { repetition ->
            measure("list-1000-${repetition + 1}") {
                val list = compose.onNode(hasScrollToIndexAction())
                listOf(50, 150, 300, 600, 900, 600, 300, 150, 50, 0).forEach {
                    list.performScrollToIndex(it)
                    compose.mainClock.advanceTimeByFrame()
                    android.os.SystemClock.sleep(50)
                }
            }
        }
    }
    @Test fun aThousandBookmarksAndDividersRemainInteractive() {
        val marks = (0 until 1000).map { com.dimowner.audiorecorder.v2.transcription.AudioBookmark("probe-$it", it * 120L, "sample") }
        val words = (0 until 1200).map { com.dimowner.audiorecorder.v2.transcription.TranscriptWord("word$it", it * 100L, it * 100L + 80) }
        val position = mutableStateOf(30000L)
        compose.setContent { AppTheme(darkTheme = false) {
            androidx.compose.foundation.layout.Column {
                TimelineWaveform(TimelineWaveformState(120000, 120000, position.value, 0f, 20000, 40000, null,
                    listOf(com.dimowner.audiorecorder.v2.editing.AudioSegment(0, 120000)), bookmarks = marks), true,
                    androidx.compose.ui.unit.Dp(200f), {}, {}, {}, { _, _ -> })
                com.dimowner.audiorecorder.v2.transcription.TimedTextTrack(words, position.value, false, 1f, null, {}, bookmarks = marks)
            }
        } }
        repeat(3) { repetition ->
            measure("bookmarks-1000-${repetition + 1}") {
                val done = CountDownLatch(1); var tick = 0
                val main = Handler(compose.activity.mainLooper)
                val update = object : Runnable {
                    override fun run() {
                        position.value = 30000L + tick * 40L
                        if (++tick < 150) main.postDelayed(this, 16) else done.countDown()
                    }
                }
                compose.runOnUiThread { main.post(update) }
                try {
                    val deadline = android.os.SystemClock.elapsedRealtime() + 15000
                    while (done.count > 0 && android.os.SystemClock.elapsedRealtime() < deadline) {
                        compose.mainClock.advanceTimeByFrame(); android.os.SystemClock.sleep(16)
                    }
                    assertTrue(done.await(1, TimeUnit.SECONDS))
                } finally { main.removeCallbacks(update) }
                assertEquals(150, tick)
            }
        }
    }

}
