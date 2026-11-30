package com.dimowner.audiorecorder.v2.app.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp

fun bookmarkColorKey(id: String): Int = (id.hashCode() and Int.MAX_VALUE) % 6

@Composable
fun bookmarkColors(): List<Color> {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminanceCompat() < 0.3f
    val palette = if (dark) listOf(0xFF9ABFB9, 0xFFA9BBD1, 0xFFB5B5CE, 0xFFA0C2C9, 0xFFB5C4AC, 0xFFBFB2C4)
        else listOf(0xFF496E68, 0xFF526781, 0xFF686780, 0xFF47717A, 0xFF627454, 0xFF79647E)
    return androidx.compose.runtime.remember(dark) { palette.map { Color(it) } }
}
@Composable fun bookmarkColor(id: String): Color = bookmarkColors()[bookmarkColorKey(id)]

private fun Color.luminanceCompat() = red * 0.2126f + green * 0.7152f + blue * 0.0722f

/** Preserve the existing rounded tag geometry; only its per-bookmark color changes. */
internal fun DrawScope.drawBookmarkFlag(x: Float, top: Float, width: Float, height: Float, color: Color) {
    drawRoundRect(color, Offset(x, top), Size(width, height), CornerRadius(4.dp.toPx()))
}

@Composable fun BookmarkFlag(id: String, label: String, modifier: Modifier = Modifier) {
    val color = bookmarkColor(id)
    val foreground = if (color.luminanceCompat() < 0.5f) Color.White else Color(0xFF172023)
    Box(modifier.clearAndSetSemantics { }.background(color, RoundedCornerShape(4.dp))
        .defaultMinSize(minWidth = 24.dp, minHeight = 20.dp).padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center) { Text(label, color = foreground, fontSize = 12.sp) }
}

/** Draw inside existing word padding: no new characters, layout width or pointer handlers. */
@Composable
fun BookmarkTextDividers(leading: List<com.dimowner.audiorecorder.v2.transcription.AudioBookmark>,
    trailing: List<com.dimowner.audiorecorder.v2.transcription.AudioBookmark>, modifier: Modifier = Modifier) {
    val colors = bookmarkColors()
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    Canvas(modifier) {
        fun bars(marks: List<com.dimowner.audiorecorder.v2.transcription.AudioBookmark>, atStart: Boolean) {
            marks.take(3).forEachIndexed { index, mark ->
                val inset = (1 + index * 2).dp.toPx()
                val leftSide = atStart != rtl
                val x = if (leftSide) inset else size.width - inset
                drawLine(colors[bookmarkColorKey(mark.id)], Offset(x, size.height * 0.22f), Offset(x, size.height * 0.78f), 1.dp.toPx())
            }
            if (marks.size > 3) {
                val leftSide = atStart != rtl
                val a = if (leftSide) 1.dp.toPx() else size.width - 5.dp.toPx()
                drawLine(colors[bookmarkColorKey(marks.first().id)], Offset(a, size.height * 0.5f),
                    Offset(a + 4.dp.toPx(), size.height * 0.5f), 1.dp.toPx())
            }
        }
        bars(leading, true); bars(trailing, false)
    }
}
