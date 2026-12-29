package app.malgyeol.feature.transcript

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.model.RecordingDetail
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.drawWaveformBar
import app.malgyeol.core.ui.panel
import app.malgyeol.core.ui.resampleWaveform
import app.malgyeol.core.ui.tabular
import app.malgyeol.feature.transcript.playback.PlaybackState
import app.malgyeol.core.ui.R as UiR

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
private const val SKIP_MILLIS = 10_000L

/** 화면 아래에 늘 있는 재생기. */
@Composable
internal fun PlayerBar(
    state: PlaybackState,
    waveform: FloatArray?,
    detail: RecordingDetail,
    isBlocked: Boolean,
    onPlayOrPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onSpeed: (Float) -> Unit,
) {
    val duration = detail.recording.durationMillis
    val canPlay = state.isReady && !isBlocked && duration > 0
    Surface(
        color = MaterialTheme.colorScheme.panel,
        shape = MaterialTheme.shapes.large.copy(
            bottomStart = androidx.compose.foundation.shape.CornerSize(0.dp),
            bottomEnd = androidx.compose.foundation.shape.CornerSize(0.dp),
        ),
    ) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = ScreenPadding, vertical = 16.dp)) {
            Scrubber(
                waveform = waveform ?: FloatArray(0),
                position = state.positionMillis,
                duration = duration,
                markers = remember(detail.markers) { detail.markers.map { it.positionMillis } },
                isEnabled = canPlay,
                onSeek = onSeek,
            )
            val notice = when {
                isBlocked -> R.string.transcript_play_blocked
                state.hasFailed -> R.string.transcript_play_failed
                else -> null
            }
            if (notice != null) {
                Text(
                    stringResource(notice),
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // 양쪽 폭을 같게 해서 재생 단추가 늘 화면 가운데에 온다.
                SpeedButton(state.speed, canPlay, onSpeed, Modifier.width(72.dp))
                IconButton({ onSeek((state.positionMillis - SKIP_MILLIS).coerceAtLeast(0)) }, Modifier.size(56.dp), canPlay) {
                    Icon(painterResource(UiR.drawable.ic_replay_10), stringResource(R.string.transcript_back_10), Modifier.size(32.dp))
                }
                FilledIconButton(onPlayOrPause, Modifier.size(72.dp), canPlay, CircleShape) {
                    Icon(
                        painterResource(if (state.isPlaying) UiR.drawable.ic_pause else UiR.drawable.ic_play),
                        stringResource(if (state.isPlaying) R.string.transcript_pause else R.string.transcript_play),
                        Modifier.size(36.dp),
                    )
                }
                IconButton({ onSeek((state.positionMillis + SKIP_MILLIS).coerceAtMost(duration)) }, Modifier.size(56.dp), canPlay) {
                    Icon(painterResource(UiR.drawable.ic_forward_10), stringResource(R.string.transcript_forward_10), Modifier.size(32.dp))
                }
                Spacer(Modifier.width(72.dp))
            }
        }
    }
}

/** 파형이 곧 재생 막대다. 누르거나 끌면 그 자리로 간다. 손을 뗄 때 한 번만 옮긴다. */
@Composable
private fun Scrubber(
    waveform: FloatArray,
    position: Long,
    duration: Long,
    markers: List<Long>,
    isEnabled: Boolean,
    onSeek: (Long) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val fraction = when {
        isDragging -> dragFraction
        duration == 0L -> 0f
        else -> (position.toFloat() / duration).coerceIn(0f, 1f)
    }
    val shownPosition = (fraction * duration).toLong()
    val label = stringResource(R.string.transcript_position)
    val value = stringResource(R.string.transcript_position_value, clockText(shownPosition), clockText(duration))
    val seek by rememberUpdatedState { target: Float -> onSeek((target * duration).toLong()) }

    Canvas(
        Modifier
            .fillMaxWidth()
            .height(64.dp)
            .semantics {
                contentDescription = label
                stateDescription = value
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                if (isEnabled) setProgress { seek(it); true }
            }
            .pointerInput(isEnabled) {
                if (!isEnabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    dragFraction = (down.position.x / size.width).coerceIn(0f, 1f)
                    isDragging = true
                    val isFinished = horizontalDrag(down.id) { change ->
                        change.consume()
                        dragFraction = (change.position.x / size.width).coerceIn(0f, 1f)
                    }
                    if (isFinished) seek(dragFraction)
                    isDragging = false
                }
            },
    ) {
        val barWidth = 2.dp.toPx()
        val step = 4.dp.toPx()
        val count = (size.width / step).toInt()
        val bars = waveform.resampleWaveform(count)
        val spacing = if (bars.isEmpty()) step else size.width / bars.size
        val playhead = fraction * size.width
        bars.forEachIndexed { index, height ->
            val x = (index + 0.5f) * spacing
            drawWaveformBar(x, height, barWidth, if (x <= playhead) colors.onSurface else colors.outline)
        }
        if (duration > 0) {
            for (marker in markers) {
                drawCircle(colors.tertiary, 3.dp.toPx(), Offset(marker.toFloat() / duration * size.width, 4.dp.toPx()))
            }
        }
        drawLine(colors.tertiary, Offset(playhead, 0f), Offset(playhead, size.height), 2.dp.toPx())
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(clockText(shownPosition), style = MaterialTheme.typography.labelLarge.tabular)
        Text(clockText(duration), style = MaterialTheme.typography.labelLarge.tabular, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun SpeedButton(speed: Float, isEnabled: Boolean, onSelect: (Float) -> Unit, modifier: Modifier) {
    var isOpen by remember { mutableStateOf(false) }
    val description = stringResource(R.string.transcript_speed, speed.label())
    Box(modifier) {
        TextButton({ isOpen = true }, Modifier.semantics { contentDescription = description }, isEnabled) {
            Text(stringResource(R.string.transcript_speed_value, speed.label()), maxLines = 1)
        }
        DropdownMenu(isOpen, { isOpen = false }, shape = MaterialTheme.shapes.medium) {
            SPEEDS.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.transcript_speed_value, option.label())) },
                    trailingIcon = {
                        if (option == speed) Icon(painterResource(UiR.drawable.ic_check), contentDescription = null)
                    },
                    onClick = { isOpen = false; onSelect(option) },
                )
            }
        }
    }
}

/** 1.0 은 「1」, 1.25 는 「1.25」. */
private fun Float.label(): String = toString().removeSuffix(".0")
