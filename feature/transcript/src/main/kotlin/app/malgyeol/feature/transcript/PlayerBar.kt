package app.malgyeol.feature.transcript

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.model.RecordingDetail
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.drawWaveformBar
import app.malgyeol.core.ui.panel
import app.malgyeol.core.ui.resampleWaveform
import app.malgyeol.core.ui.tabular
import app.malgyeol.feature.transcript.playback.PlaybackState
import app.malgyeol.feature.transcript.playback.RepeatRange
import kotlinx.coroutines.flow.StateFlow
import app.malgyeol.core.ui.R as UiR

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
private const val SHORT_SKIP_MILLIS = 5_000L
private const val LONG_SKIP_MILLIS = 10_000L

/** 화면 아래에 늘 있는 재생기. */
@Composable
internal fun PlayerBar(
    state: PlaybackState,
    positions: StateFlow<Long>,
    waveform: FloatArray?,
    detail: RecordingDetail,
    isBlocked: Boolean,
    onPlayOrPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onSpeed: (Float) -> Unit,
    onRepeat: () -> Unit,
) {
    val position by positions.collectAsStateWithLifecycle()
    val duration = detail.recording.durationMillis
    val canPlay = state.isReady && !isBlocked && duration > 0
    Surface(
        color = MaterialTheme.colorScheme.panel,
        shape = MaterialTheme.shapes.large.copy(
            bottomStart = androidx.compose.foundation.shape.CornerSize(0.dp),
            bottomEnd = androidx.compose.foundation.shape.CornerSize(0.dp),
        ),
    ) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = ScreenPadding, vertical = 12.dp)) {
            val notice = when {
                isBlocked -> R.string.transcript_play_blocked
                state.hasFailed -> R.string.transcript_play_failed
                else -> null
            }
            if (notice != null) {
                Text(
                    stringResource(notice),
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            val scrubber = @Composable {
                Scrubber(
                    waveform = waveform ?: FloatArray(0),
                    position = position,
                    duration = duration,
                    markers = remember(detail.markers) { detail.markers.map { it.positionMillis } },
                    repeat = state.repeat,
                    isEnabled = canPlay,
                    onSeek = onSeek,
                ) {
                    SpeedButton(state.speed, canPlay, onSpeed)
                    RepeatButton(state.repeat, canPlay, onRepeat)
                }
            }
            val onSkip = { millis: Long -> onSeek((position + millis).coerceIn(0, duration)) }
            if (isWindowLow()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f)) { scrubber() }
                    PlayButtons(state.isPlaying, canPlay, onPlayOrPause, onSkip)
                }
            } else {
                scrubber()
                PlayButtons(state.isPlaying, canPlay, onPlayOrPause, onSkip, Modifier.fillMaxWidth())
            }
        }
    }
}

/** 가로로 눕힌 폰처럼 낮은 화면. 재생기를 한 줄로 눕혀 글이 보일 자리를 남긴다. */
@Composable
private fun isWindowLow(): Boolean =
    with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < LOW_WINDOW_HEIGHT

private val LOW_WINDOW_HEIGHT = 480.dp

@Composable
private fun PlayButtons(
    isPlaying: Boolean,
    isEnabled: Boolean,
    onPlayOrPause: () -> Unit,
    onSkip: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
        IconButton({ onSkip(-LONG_SKIP_MILLIS) }, Modifier.size(52.dp), isEnabled) {
            Icon(painterResource(UiR.drawable.ic_replay_10), stringResource(R.string.transcript_back_10), Modifier.size(30.dp))
        }
        SkipButton(R.string.transcript_back_5_label, R.string.transcript_back_5, isEnabled) { onSkip(-SHORT_SKIP_MILLIS) }
        FilledIconButton(onPlayOrPause, Modifier.size(68.dp), isEnabled, CircleShape) {
            Icon(
                painterResource(if (isPlaying) UiR.drawable.ic_pause else UiR.drawable.ic_play),
                stringResource(if (isPlaying) R.string.transcript_pause else R.string.transcript_play),
                Modifier.size(34.dp),
            )
        }
        SkipButton(R.string.transcript_forward_5_label, R.string.transcript_forward_5, isEnabled) { onSkip(SHORT_SKIP_MILLIS) }
        IconButton({ onSkip(LONG_SKIP_MILLIS) }, Modifier.size(52.dp), isEnabled) {
            Icon(painterResource(UiR.drawable.ic_forward_10), stringResource(R.string.transcript_forward_10), Modifier.size(30.dp))
        }
    }
}

@Composable
private fun SkipButton(@StringRes label: Int, @StringRes description: Int, isEnabled: Boolean, onClick: () -> Unit) {
    val spoken = stringResource(description)
    TextButton(
        onClick,
        Modifier.heightIn(min = 52.dp).clearAndSetSemantics {
            contentDescription = spoken
            role = Role.Button
            if (isEnabled) onClick { onClick(); true } else disabled()
        },
        isEnabled,
        contentPadding = PaddingValues(horizontal = 8.dp),
    ) { Text(stringResource(label), style = MaterialTheme.typography.labelLarge.tabular, maxLines = 1) }
}

/** 지금 누르면 무엇을 하는지를 적는다. 정한 구간은 파형 위에 보인다. */
@Composable
private fun RepeatButton(repeat: RepeatRange?, isEnabled: Boolean, onClick: () -> Unit) {
    val label = when {
        repeat == null -> R.string.transcript_repeat
        repeat.endMillis == null -> R.string.transcript_repeat_until_here
        else -> R.string.transcript_repeat_stop
    }
    val range = repeat?.endMillis?.let { stringResource(R.string.transcript_repeat_range, clockText(repeat.startMillis), clockText(it)) }
    TextButton(onClick, Modifier.semantics { if (range != null) stateDescription = range }, isEnabled) {
        Text(stringResource(label), maxLines = 1)
    }
}

/** 파형이 곧 재생 막대다. 누르거나 끌면 그 자리로 간다. 손을 뗄 때 한 번만 옮긴다. */
@Composable
private fun Scrubber(
    waveform: FloatArray,
    position: Long,
    duration: Long,
    markers: List<Long>,
    repeat: RepeatRange?,
    isEnabled: Boolean,
    onSeek: (Long) -> Unit,
    controls: @Composable () -> Unit,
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
            .height(48.dp)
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
            if (repeat != null) {
                val from = repeat.startMillis.toFloat() / duration * size.width
                val to = (repeat.endMillis ?: shownPosition).coerceAtLeast(repeat.startMillis).toFloat() / duration * size.width
                drawRect(colors.tertiary.copy(alpha = 0.16f), Offset(from, 0f), Size((to - from).coerceAtLeast(barWidth), size.height))
            }
            for (marker in markers) {
                drawCircle(colors.tertiary, 3.dp.toPx(), Offset(marker.toFloat() / duration * size.width, 4.dp.toPx()))
            }
        }
        drawLine(colors.tertiary, Offset(playhead, 0f), Offset(playhead, size.height), 2.dp.toPx())
    }
    // 글자를 크게 하면 한 줄에 다 들어가지 않는다. 그때는 다음 줄로 넘긴다.
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(clockText(shownPosition), style = MaterialTheme.typography.labelLarge.tabular)
        controls()
        Text(clockText(duration), style = MaterialTheme.typography.labelLarge.tabular, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun SpeedButton(speed: Float, isEnabled: Boolean, onSelect: (Float) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    val description = stringResource(R.string.transcript_speed, speed.label())
    Box {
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
