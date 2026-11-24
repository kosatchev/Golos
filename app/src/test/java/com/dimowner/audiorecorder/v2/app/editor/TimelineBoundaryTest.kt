package com.dimowner.audiorecorder.v2.app.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.dimowner.audiorecorder.v2.app.components.drawTimelineBoundary
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 29], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TimelineBoundaryTest {
    @Test fun tagsAtBothEdgesAreContainedAndHaveNoTailBelowTheLabel() {
        val image = Bitmap.createBitmap(200, 160, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image); canvas.drawColor(Color.WHITE)
        drawTimelineBoundary(canvas, 200f, 160f, 0f, 1f, 12f, Color.BLUE, Color.WHITE, "A")
        drawTimelineBoundary(canvas, 200f, 160f, 200f, 1f, 12f, Color.RED, Color.WHITE, "B")
        assertEquals(Color.BLUE, image.getPixel(8, 148))
        assertEquals(Color.RED, image.getPixel(192, 148))
        for (x in 0 until 200) for (y in 153 until 160) assertEquals(Color.WHITE, image.getPixel(x, y))
        for (x in 0 until 200) for (y in 0 until 26) assertEquals(Color.WHITE, image.getPixel(x, y))
    }
}
