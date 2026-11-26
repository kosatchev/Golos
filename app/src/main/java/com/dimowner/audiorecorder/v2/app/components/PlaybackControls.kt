package com.dimowner.audiorecorder.v2.app.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.home.PlaybackActionButton
import com.dimowner.audiorecorder.v2.app.home.PlaybackSpeedMenu
import com.dimowner.audiorecorder.v2.data.model.PlaybackSpeed

/** One layout for both the main player and the audio editor. */
@Composable
internal fun PlaybackControls(isPlaying: Boolean, repeat: Boolean, speed: PlaybackSpeed,
    onPlayPause: () -> Unit, onStop: () -> Unit, onRepeat: () -> Unit,
    onSpeed: (PlaybackSpeed) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(3f)) {
            Box(Modifier.weight(1f).height(52.dp), contentAlignment = Alignment.Center) {
                PlaybackControlTooltip(stringResource(R.string.editor_loop)) {
                    RepeatToggleButton(checked = repeat, onCheckedChange = { onRepeat() }, enabled = enabled) {
                        Icon(Icons.Default.Repeat, stringResource(R.string.editor_loop))
                    }
                }
            }
            Box(Modifier.weight(1f).height(52.dp), contentAlignment = Alignment.Center) {
                PlaybackControlTooltip(stringResource(if (isPlaying) R.string.button_pause else R.string.btn_play)) {
                    PlaybackActionButton(onClick = onPlayPause, isPlaying = isPlaying, enabled = enabled)
                }
            }
            Box(Modifier.weight(1f).height(52.dp), contentAlignment = Alignment.Center) {
                PlaybackControlTooltip(stringResource(R.string.editor_stop)) {
                    PlaybackActionButton(onClick = onStop, stop = true, enabled = enabled, description = stringResource(R.string.editor_stop))
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f).height(52.dp), contentAlignment = Alignment.Center) {
            PlaybackSpeedMenu(speed, onSpeed, alpha = 1f, isShown = true, enabled = enabled)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackControlTooltip(label: String, content: @Composable () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState(), content = content)
}
