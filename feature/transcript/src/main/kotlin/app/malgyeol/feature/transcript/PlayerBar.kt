package app.malgyeol.feature.transcript

import androidx.annotation.DrawableRes
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.model.RecordingDetail
import app.malgyeol.core.ui.AppMenu
import app.malgyeol.core.ui.MenuItem
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.SheetPadding
import app.malgyeol.core.ui.drawWaveformBar
import app.malgyeol.core.ui.floating
import app.malgyeol.core.ui.resampleWaveform
import app.malgyeol.core.ui.tabular
import app.malgyeol.feature.transcript.playback.PlaybackState
import app.malgyeol.feature.transcript.playback.RepeatRange
import kotlinx.coroutines.flow.StateFlow
import app.malgyeol.core.ui.R as UiR

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
private const val SHORT_SKIP_MILLIS = 5_000L
private const val LONG_SKIP_MILLIS = 10_000L

/** 화면 아래에 늘 있는 재생기. 글을 가리는 만큼 낮게 만든다. */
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
    // 1초에 스무 번 바뀐다. 읽는 곳만 다시 그리도록 값이 아니라 읽는 길을 넘긴다.
    val latest = positions.collectAsStateWithLifecycle()
    val position = remember(latest) { { latest.value } }
    val duration = detail.recording.durationMillis
    val canPlay = state.isReady && !isBlocked && duration > 0
    val square = CornerSize(0.dp)
    Surface(
        shape = MaterialTheme.shapes.large.copy(bottomStart = square, bottomEnd = square),
        color = MaterialTheme.colorScheme.floating,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 8.dp,
    ) {
        Column(Modifier.navigationBarsPadding().padding(top = 8.dp, bottom = 8.dp)) {
            val notice = when {
                isBlocked -> R.string.transcript_play_blocked
                state.hasFailed -> R.string.transcript_play_failed
                else -> null
            }
            if (notice != null) {
                Text(
                    stringResource(notice),
                    Modifier.fillMaxWidth().padding(horizontal = SheetPadding, vertical = 4.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            val scrubber = @Composable { modifier: Modifier ->
                Scrubber(
                    waveform = waveform ?: FloatArray(0),
                    position = position,
                    duration = duration,
                    markers = remember(detail.markers) { detail.markers.map { it.positionMillis } },
                    repeat = state.repeat,
                    isEnabled = canPlay,
                    onSeek = onSeek,
                    modifier = modifier.padding(horizontal = ScreenPadding),
                )
            }
            val buttons = @Composable { modifier: Modifier ->
                PlayButtons(
                    state, canPlay, onPlayOrPause,
                    onSkip = { onSeek((position() + it).coerceIn(0, duration)) },
                    onSpeed, onRepeat,
                    modifier.padding(horizontal = 8.dp),
                )
            }
            if (isWindowLow()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    scrubber(Modifier.weight(1f))
                    buttons(Modifier.weight(1f))
                }
            } else {
                scrubber(Modifier)
                buttons(Modifier)
            }
        }
    }
}

/** 가로로 눕힌 폰처럼 낮은 화면. 재생기를 한 줄로 눕혀 글이 보일 자리를 남긴다. */
@Composable
private fun isWindowLow(): Boolean = LocalWindowInfo.current.containerDpSize.height < LOW_WINDOW_HEIGHT

private val LOW_WINDOW_HEIGHT = 480.dp

/** 재생을 가운데 두고 뒤로 가는 것은 왼쪽, 앞으로 가는 것은 오른쪽. 양 끝은 듣는 방법이다. */
@Composable
private fun PlayButtons(
    state: PlaybackState,
    isEnabled: Boolean,
    onPlayOrPause: () -> Unit,
    onSkip: (Long) -> Unit,
    onSpeed: (Float) -> Unit,
    onRepeat: () -> Unit,
    modifier: Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        val side = Modifier.weight(1f).height(56.dp)
        SpeedButton(state.speed, isEnabled, onSpeed, side)
        PlayerButton(UiR.drawable.ic_replay_10, stringResource(R.string.transcript_back_10), isEnabled, side) { onSkip(-LONG_SKIP_MILLIS) }
        PlayerButton(UiR.drawable.ic_replay_5, stringResource(R.string.transcript_back_5), isEnabled, side) { onSkip(-SHORT_SKIP_MILLIS) }
        FilledIconButton(onPlayOrPause, Modifier.size(60.dp), isEnabled, CircleShape) {
            Icon(
                painterResource(if (state.isPlaying) UiR.drawable.ic_pause else UiR.drawable.ic_play),
                stringResource(if (state.isPlaying) R.string.transcript_pause else R.string.transcript_play),
                Modifier.size(32.dp),
            )
        }
        PlayerButton(UiR.drawable.ic_forward_5, stringResource(R.string.transcript_forward_5), isEnabled, side) { onSkip(SHORT_SKIP_MILLIS) }
        PlayerButton(UiR.drawable.ic_forward_10, stringResource(R.string.transcript_forward_10), isEnabled, side) { onSkip(LONG_SKIP_MILLIS) }
        RepeatButton(state.repeat, isEnabled, side, onRepeat)
    }
}

@Composable
private fun PlayerButton(
    @DrawableRes icon: Int,
    description: String,
    isEnabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    IconButton(onClick, modifier, isEnabled) { Icon(painterResource(icon), description, Modifier.size(28.dp)) }
}

private val BAR_STEP = 4.dp

/** 파형, 되풀이하는 구간, 북마크, 지금 자리. */
private fun DrawScope.drawTimeline(
    bars: FloatArray,
    position: Long,
    duration: Long,
    markers: List<Long>,
    repeat: RepeatRange?,
    colors: ColorScheme,
) {
    fun xOf(millis: Long) = if (duration > 0) millis.toFloat() / duration * size.width else 0f
    val barWidth = 2.dp.toPx()
    val spacing = if (bars.isEmpty()) 0f else size.width / bars.size
    val playhead = xOf(position)
    bars.forEachIndexed { index, height ->
        val x = (index + 0.5f) * spacing
        drawWaveformBar(x, height, barWidth, if (x <= playhead) colors.onSurface else colors.outline)
    }
    if (repeat != null) {
        val from = xOf(repeat.startMillis)
        val to = xOf((repeat.endMillis ?: position).coerceAtLeast(repeat.startMillis))
        drawRect(colors.tertiary.copy(alpha = 0.16f), Offset(from, 0f), Size((to - from).coerceAtLeast(barWidth), size.height))
    }
    for (marker in markers) drawCircle(colors.onSurface, 3.dp.toPx(), Offset(xOf(marker), 4.dp.toPx()))
    drawLine(colors.tertiary, Offset(playhead, 0f), Offset(playhead, size.height), 2.dp.toPx())
}

/** 그림으로 알기 어려워 글로 적은 단추. 글자를 크게 해도 이웃 단추를 밀지 않고 제 칸 안에서 줄어든다. */
@Composable
private fun WordButton(
    word: String,
    description: String,
    isEnabled: Boolean,
    modifier: Modifier,
    colors: ButtonColors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
    onClick: () -> Unit,
) {
    TextButton(
        onClick,
        modifier.semantics { contentDescription = description },
        isEnabled,
        contentPadding = PaddingValues(horizontal = 4.dp),
        colors = colors,
    ) {
        val largest = MaterialTheme.typography.labelLarge.fontSize
        Text(word, autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = largest), maxLines = 1)
    }
}

/** 누를 때마다 시작, 끝, 끄기로 넘어간다. TalkBack 은 지금 누르면 무엇을 하는지를 읽고, 정한 구간은 파형과 그 아래에 보인다. */
@Composable
private fun RepeatButton(repeat: RepeatRange?, isEnabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val action = when {
        repeat == null -> R.string.transcript_repeat
        repeat.endMillis == null -> R.string.transcript_repeat_until_here
        else -> R.string.transcript_repeat_stop
    }
    val colors = MaterialTheme.colorScheme
    val isOn = repeat != null
    WordButton(
        stringResource(R.string.transcript_repeat_short), stringResource(action), isEnabled, modifier,
        if (isOn) ButtonDefaults.textButtonColors(containerColor = colors.secondaryContainer, contentColor = colors.onSecondaryContainer)
        else ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
        onClick,
    )
}

/** 정하는 중이거나 정한 구간을 말로 적는다. */
@Composable
private fun RepeatRange.text(): String {
    val start = clockText(startMillis)
    return endMillis?.let { stringResource(R.string.transcript_repeat_range, start, clockText(it)) } ?: stringResource(R.string.transcript_repeat_open, start)
}

/** 파형이 곧 재생 막대다. 누르거나 끌면 그 자리로 간다. 손을 뗄 때 한 번만 옮긴다. */
@Composable
private fun Scrubber(
    waveform: FloatArray,
    position: () -> Long,
    duration: Long,
    markers: List<Long>,
    repeat: RepeatRange?,
    isEnabled: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val shown = remember(position, duration) {
        { if (isDragging) (dragFraction * duration).toLong() else position().coerceIn(0, duration) }
    }
    // 글과 TalkBack 의 값은 초가 바뀔 때만 다시 쓴다. 파형은 그리는 자리에서 따로 읽는다.
    val shownSeconds by remember(shown) { derivedStateOf { shown() / 1000 } }
    val shownPosition = shownSeconds * 1000
    val label = stringResource(R.string.transcript_position)
    val value = stringResource(R.string.transcript_position_value, clockText(shownPosition), clockText(duration))
    val seek by rememberUpdatedState { target: Float -> onSeek((target * duration).toLong()) }

    Column(modifier) {
        Spacer(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .semantics {
                    contentDescription = label
                    stateDescription = value
                    progressBarRangeInfo = ProgressBarRangeInfo(if (duration > 0) shownPosition.toFloat() / duration else 0f, 0f..1f)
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
                }
                .drawWithCache {
                    val bars = waveform.resampleWaveform((size.width / BAR_STEP.toPx()).toInt())
                    onDrawBehind { drawTimeline(bars, shown(), duration, markers, repeat, colors) }
                },
        )
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val style = MaterialTheme.typography.labelMedium.tabular
            Text(clockText(shownPosition), style = style)
            Text(repeat?.text().orEmpty(), Modifier.weight(1f), style = style, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
            Text(clockText(duration), style = style, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun SpeedButton(speed: Float, isEnabled: Boolean, onSelect: (Float) -> Unit, modifier: Modifier) {
    var isOpen by remember { mutableStateOf(false) }
    val description = stringResource(R.string.transcript_speed, speed.label())
    Box(modifier, contentAlignment = Alignment.Center) {
        WordButton(stringResource(R.string.transcript_speed_value, speed.label()), description, isEnabled, Modifier.fillMaxSize()) { isOpen = true }
        AppMenu(isOpen, { isOpen = false }) {
            SPEEDS.forEach { option ->
                MenuItem(stringResource(R.string.transcript_speed_value, option.label()), { isOpen = false; onSelect(option) }, isChosen = option == speed)
            }
        }
    }
}

/** 1.0 은 「1」, 1.25 는 「1.25」. */
private fun Float.label(): String = toString().removeSuffix(".0")
