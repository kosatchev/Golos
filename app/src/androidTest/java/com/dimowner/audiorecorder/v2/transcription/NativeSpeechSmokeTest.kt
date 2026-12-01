package com.dimowner.audiorecorder.v2.transcription

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Real packaged model/JNI/CPU inference, using synthetic silence and an owned cache directory. */
class NativeSpeechSmokeTest {
    @Test fun bundledModelOpensDecodesAndResetsWithoutTouchingRecordingsOrSettings() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = RecognitionModel.bundled
        val directory = File(context.cacheDir, "native-speech-smoke-${UUID.randomUUID()}")
        var handle = 0L
        try {
            val file = BundledSpeechModel(directory, SpeechAsset(model.file, model.size, model.sha256))
                .install({ context.assets.open("models/${model.file}") }, {})
            handle = CpuSpeechNative.open(file.path, 2)
            assertTrue("${model.displayName} failed to open", handle != 0L)
            assertEquals("cpu", CpuSpeechNative.backend(handle).lowercase(java.util.Locale.ROOT))
            val pcm = FloatArray(32_000)
            val completed = mutableListOf<Int>()
            val count = CpuSpeechNative.transcribe(handle, pcm, true, NativeSegment { at, _ -> completed += at })
            assertEquals(pcm.size, count)
            assertTrue(completed.isNotEmpty())
            assertTrue(completed.all { it in 0..pcm.size })
            assertTrue(CpuSpeechNative.tokenData(handle).isNotEmpty())
            CpuSpeechNative.reset(handle)
            assertEquals(160, CpuSpeechNative.transcribe(handle, FloatArray(160), true, NativeSegment { _, _ -> }))
            val skipped = com.google.gson.JsonParser.parseString(CpuSpeechNative.tokenData(handle).toString(Charsets.UTF_8)).asJsonObject
            assertEquals("", skipped.get("text").asString)
            assertEquals(0, skipped.getAsJsonArray("tokens").size())
        } finally {
            if (handle != 0L) CpuSpeechNative.close(handle)
            directory.deleteRecursively()
        }
    }
}
