package com.dimowner.audiorecorder.v2.app.records

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

internal enum class RecordsHeaderMode { BROWSE, SEARCH, SELECTION }

/** An outgoing header stays drawable, but cannot receive input or accessibility focus. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecordsHeaderTransition(mode: RecordsHeaderMode, horizontal: Boolean = false, content: @Composable (RecordsHeaderMode, Boolean) -> Unit) {
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val size = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()
    AnimatedContent(mode, modifier = Modifier.fillMaxWidth().clipToBounds(), label = "recordsHeader",
        transitionSpec = {
            if (horizontal) {
                val enter = if (targetState == RecordsHeaderMode.SEARCH)
                    slideInHorizontally(spatial) { -it } else fadeIn(effects)
                val exit = if (initialState == RecordsHeaderMode.SEARCH)
                    slideOutHorizontally(spatial) { -it } else fadeOut(effects)
                (enter togetherWith exit).using(null)
            } else (fadeIn(effects) + slideInVertically(spatial) { it / 10 }) togetherWith
                (fadeOut(effects) + slideOutVertically(spatial) { -it / 10 }) using
                SizeTransform(sizeAnimationSpec = { _, _ -> size })
        }) { shown ->
        val active = shown == mode
        Box(Modifier.fillMaxWidth().focusProperties { canFocus = active }
            .then(if (active) Modifier else Modifier.clearAndSetSemantics {})
            .pointerInput(active) {
                if (!active) awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }) {
            content(shown, active)
        }
    }
}
