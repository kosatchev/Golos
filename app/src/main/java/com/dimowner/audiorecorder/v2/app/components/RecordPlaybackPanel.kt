package com.dimowner.audiorecorder.v2.app.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.getTestWaveformData
import com.dimowner.audiorecorder.v2.app.components.PlayerUiState
import com.dimowner.audiorecorder.v2.app.home.PlaybackSlider
import com.dimowner.audiorecorder.v2.app.home.PlayPanel
import com.dimowner.audiorecorder.v2.data.model.PlaybackSpeed

@Composable
internal fun RecordPlaybackPanel(
    modifier: Modifier,
    uiState: PlayerUiState,
    isBookmarked: Boolean = false,
    onProgressChange: (Float) -> Unit,
    onSeekStart: () -> Unit,
    onSeekProgress: (Long) -> Unit,
    onSeekEnd: (Long) -> Unit,
    onPlayClick: () -> Unit,
    onStopClick: () -> Unit,
    onPauseClick: () -> Unit,
    onPlaybackSpeedClick: (PlaybackSpeed) -> Unit = {},
    onBookmarkClick: () -> Unit = {},
    onRepeatClick: () -> Unit = {},
    onPrevClick: () -> Unit = {},
    onNextClick: () -> Unit = {},
    onExpandClick: () -> Unit = {},
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Grab handle indicates the panel can be dragged to dismiss.
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(width = 36.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
        )
        // Time + bookmark row
        Box(Modifier.fillMaxWidth()) {
            IconButton(onClick = onBookmarkClick, modifier = Modifier.size(48.dp).align(Alignment.CenterStart)) {
                Icon(painterResource(if (isBookmarked) R.drawable.ic_flag else R.drawable.ic_flag_outline),
                    stringResource(R.string.file_flag), modifier = Modifier.size(24.dp))
            }
            // Equal side reservations keep the clock centred even when the queue counter grows.
            Text(modifier = Modifier.align(Alignment.Center).padding(horizontal = 88.dp, vertical = 12.dp),
                textAlign = TextAlign.Center, maxLines = 1,
                text = uiState.time, color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                if (uiState.queueCounter.isNotEmpty()) Text(uiState.queueCounter,
                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 4.dp))
                IconButton(onClick = onExpandClick, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.OpenInFull, stringResource(R.string.playback_expand))
                }
            }
        }
        WaveformComposeView(
            modifier = Modifier.fillMaxWidth().height(42.dp),
            state = uiState.waveformState,
            showTimeline = false,
            onSeekStart = {
                onSeekStart()
            },
            onSeekProgress = { mills ->
                onSeekProgress(mills)
            },
            onSeekEnd = { mills ->
                onSeekEnd(mills)
            }
        )
        Row(
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                modifier = Modifier
                    .wrapContentSize()
                    .padding(8.dp, 0.dp),
                textAlign = TextAlign.Start,
                text = uiState.startTime,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                modifier = Modifier
                    .wrapContentHeight().weight(1f)
                    .padding(8.dp, 4.dp, 8.dp, 0.dp),
                textAlign = TextAlign.Center,
                text = uiState.recordName,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                modifier = Modifier
                    .wrapContentSize()
                    .padding(8.dp, 0.dp),
                textAlign = TextAlign.Start,
                text = uiState.endTime,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        PlaybackSlider(
            progress = uiState.progress,
            onProgressChange = onProgressChange
        )
        // Prev / Play controls / Next row
        // Row mirrors button positions in RTL automatically, but the skip icons keep
        // their fixed visual direction, so swap which callback each button fires to
        // match what its position/icon now indicates.
        val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        Row(
            // Tight padding: the play controls, the speed menu and the prev/next buttons all share
            // this row, which barely fits on a narrow screen.
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = if (isRtl) onNextClick else onPrevClick,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_skip_previous),
                    contentDescription = stringResource(id = R.string.btn_previous),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            PlayPanel(
                modifier = Modifier.wrapContentHeight().wrapContentSize(),
                showPause = uiState.showPause,
                showStop = uiState.showStop,
                selectedSpeed = uiState.playbackSpeed,
                onPlayClick = { onPlayClick() },
                onStopClick = { onStopClick() },
                onPauseClick = { onPauseClick() },
                onPlaybackSpeedClick = onPlaybackSpeedClick,
                repeat = uiState.playbackInterval?.repeat == true,
                onRepeat = onRepeatClick,
                repeatEnabled = uiState.recordPath.isNotEmpty() && uiState.waveformState.durationMills > 0,
            )
            Spacer(modifier = Modifier.weight(1f))
            IconButton(
                onClick = if (isRtl) onPrevClick else onNextClick,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_skip_next),
                    contentDescription = stringResource(id = R.string.btn_next),
                )
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Preview
@Composable
fun PlaybackPanelPreview() {
    Surface(
        modifier = Modifier.fillMaxSize()
    ) {
        RecordPlaybackPanel(
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp),
            uiState = PlayerUiState(
                waveformState = getTestWaveformData(),
                startTime = "00:00",
                endTime = "3:42",
                time = "1:51",
                recordName = "Test Record Name",
            ),
            isBookmarked = false,
            onProgressChange = {},
            onSeekStart = {},
            onSeekProgress = {},
            onSeekEnd = {},
            onPlayClick = {},
            onStopClick = {},
            onPauseClick = {},
            onBookmarkClick = {},
            onPrevClick = {},
            onNextClick = {},
        )
    }
}
