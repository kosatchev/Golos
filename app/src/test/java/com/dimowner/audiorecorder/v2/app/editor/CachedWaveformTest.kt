package com.dimowner.audiorecorder.v2.app.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.dimowner.audiorecorder.v2.app.components.CachedWaveform
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 29], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CachedWaveformTest {
    @Test fun quietPeaksKeepTheirOriginalHeightAndDoNotGrowToHalfScale() {
        val waveform = CachedWaveform(intArrayOf(6553, 26214))
        val image = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(Color.WHITE)
        waveform.draw(canvas, 0f, 100f, 100f, 50f, 50f, Color.BLUE)
        assertEquals(Color.WHITE, image.getPixel(25, 35))
        assertEquals(Color.BLUE, image.getPixel(25, 45))
        assertEquals(Color.BLUE, image.getPixel(75, 15))
        assertEquals(Color.WHITE, image.getPixel(75, 5))
    }

    @Test fun theCachedGeometrySurvivesZoomAndSourceArrayChangesWithoutRebuilding() {
        val source = intArrayOf(6553, 26214)
        val waveform = CachedWaveform(source)
        source.fill(32767)
        val image = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(Color.WHITE)
        waveform.draw(canvas, 0f, 200f, 100f, 50f, 50f, Color.BLUE)
        assertEquals(Color.WHITE, image.getPixel(50, 35))
        assertEquals(Color.BLUE, image.getPixel(50, 45))
        canvas.drawColor(Color.WHITE)
        waveform.draw(canvas, -100f, 200f, 100f, 50f, 50f, Color.BLUE)
        assertEquals(Color.BLUE, image.getPixel(50, 15))
        assertEquals(Color.WHITE, image.getPixel(50, 5))
    }
}
