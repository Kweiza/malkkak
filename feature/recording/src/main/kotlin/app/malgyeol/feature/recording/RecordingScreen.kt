package app.malgyeol.feature.recording

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.malgyeol.core.audio.capture.CaptureMeter
import app.malgyeol.core.audio.capture.CapturePhase
import app.malgyeol.core.audio.device.Microphone
import app.malgyeol.core.audio.recorder.Memo
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.RecorderState
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.model.Marker
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.floating
import app.malgyeol.core.ui.onRecord
import app.malgyeol.core.ui.record
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.R as UiR

/** @param active null 이면 마이크를 여는 중이다. */
@OptIn(ExperimentalMaterial3Api::class)
/** 이 녹음에서 쓰다 만 메모. 새로 쓰면 녹음기가 쥔 것을 덮으므로 이것부터 연다. */
private fun Recorder.memoOf(active: RecorderState.Active?): Memo? = memo.value?.takeIf { it.recordingId == active?.recordingId }

@Composable
internal fun RecordingScreen(
    active: RecorderState.Active?,
    meter: CaptureMeter,
    markers: List<Marker>,
    microphones: List<Microphone>,
    hasTrash: Boolean,
    recorder: Recorder,
    onClose: () -> Unit,
) {
    var memo by rememberSaveable(stateSaver = MemoSaver) { mutableStateOf(null) }
    var isPickingMicrophone by rememberSaveable { mutableStateOf(false) }
    // 최근 앱에서 쓸어낸 뒤에도 녹음과 쓰던 메모는 남아 있다. 창도 이어서 연다.
    LaunchedEffect(active?.recordingId) { if (memo == null) memo = recorder.memoOf(active) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        active?.title.orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { BackButton(onClose) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { insets ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(insets).padding(horizontal = ScreenPadding)) {
            val readout: @Composable ColumnScope.(waveformHeight: Dp, gap: Dp) -> Unit = { waveformHeight, gap ->
                Status(active)
                Clock(meter.elapsedMillis)
                LiveWaveform(meter, markers, active.isRunning, Modifier.padding(vertical = gap).fillMaxWidth().height(waveformHeight))
                InputLine(active, meter, hasTrash) { isPickingMicrophone = true }
            }
            val memoButton: @Composable ColumnScope.() -> Unit = {
                FilledTonalButton(
                    { memo = recorder.memoOf(active) ?: active?.let { Memo(it.recordingId, meter.elapsedMillis, System.currentTimeMillis()) } },
                    Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp),
                    enabled = active != null,
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.floating),
                ) {
                    Icon(painterResource(UiR.drawable.ic_edit_note), null, Modifier.size(20.dp))
                    Text(stringResource(R.string.recording_memo), Modifier.padding(start = 8.dp))
                }
            }
            if (maxHeight >= 520.dp) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(12.dp))
                    // 글자를 크게 하면 파형이 자리를 내준다. 남긴 북마크가 보이는 것이 먼저다.
                    val isRoomy = this@BoxWithConstraints.maxHeight / LocalDensity.current.fontScale >= 520.dp
                    if (isRoomy) readout(152.dp, 16.dp) else readout(72.dp, 8.dp)
                    Markers(markers, Modifier.weight(1f).padding(vertical = 8.dp))
                    memoButton()
                    Controls(active, recorder, Modifier.padding(top = 16.dp, bottom = 20.dp))
                }
            } else {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { readout(72.dp, 4.dp) }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Markers(markers, Modifier.weight(1f))
                        memoButton()
                        Controls(active, recorder, Modifier.padding(vertical = 8.dp))
                    }
                }
            }
        }
    }

    // 녹음이 끝난 뒤에 남은 메모는 [RecordingOutcomeHost] 가 이어받는다.
    memo?.takeIf { it.recordingId == active?.recordingId }?.let {
        MemoSheet(it, recorder, onSaved = { memo = null }, onLeave = { recorder.holdMemo(null); memo = null })
    }
    if (isPickingMicrophone) {
        MicrophoneSheet(
            microphones, active?.microphone, onSelect = recorder::selectMicrophone,
            onDismiss = { isPickingMicrophone = false },
        )
    }
}

internal val RecorderState.Active?.isRunning: Boolean
    get() = this != null && !isStopping && status.phase == CapturePhase.RECORDING

/** 색만으로 알리지 않는다. 점과 글이 늘 함께 있다. */
@Composable
private fun Status(active: RecorderState.Active?) {
    val color = if (active.isRunning) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.heightIn(min = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Text(stringResource(active.headline()), color = color, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun Clock(elapsedMillis: Long) {
    Text(
        clockText(elapsedMillis),
        style = MaterialTheme.typography.displayLarge.tabular,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
    )
}

/** 남긴 북마크와 메모. 방금 남긴 것이 바로 보이도록 최근 것부터. */
@Composable
private fun Markers(markers: List<Marker>, modifier: Modifier) {
    LazyColumn(modifier.fillMaxWidth()) {
        items(markers.asReversed(), key = { it.id }) { marker ->
            Row(
                Modifier.fillMaxWidth().animateItem().padding(horizontal = PanelPadding, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    clockText(marker.positionMillis),
                    style = MaterialTheme.typography.bodyLarge.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    marker.text ?: stringResource(R.string.recording_marker_bookmark),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}

@Composable
private fun Controls(active: RecorderState.Active?, recorder: Recorder, modifier: Modifier) {
    val isEnabled = active != null && !active.isStopping
    val isPaused = active?.status?.phase == CapturePhase.PAUSED
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Top,
    ) {
        ControlButton(UiR.drawable.ic_bookmark_add, R.string.recording_bookmark, isEnabled, 64.dp, recorder::addBookmark)
        if (isPaused) {
            ControlButton(UiR.drawable.ic_mic_fill, R.string.recording_resume, isEnabled, 88.dp, recorder::resume, true)
        } else {
            ControlButton(UiR.drawable.ic_pause, R.string.recording_pause, isEnabled, 88.dp, recorder::pause, true)
        }
        ControlButton(UiR.drawable.ic_stop, R.string.recording_stop, isEnabled, 64.dp, recorder::stop)
    }
}

@Composable
private fun ControlButton(
    @DrawableRes icon: Int,
    label: Int,
    isEnabled: Boolean,
    size: Dp,
    onClick: () -> Unit,
    isPrimary: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.width(96.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 큰 단추와 작은 단추의 가운데 높이를 맞춘다.
        Box(Modifier.height(88.dp), contentAlignment = Alignment.Center) {
            FilledIconButton(
                onClick,
                Modifier.size(size),
                enabled = isEnabled,
                shape = CircleShape,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = if (isPrimary) colors.record else colors.floating,
                    contentColor = if (isPrimary) colors.onRecord else colors.onSurface,
                ),
            ) { Icon(painterResource(icon), stringResource(label), Modifier.size(size * 0.42f)) }
        }
        Text(
            stringResource(label),
            Modifier.clearAndSetSemantics {},
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
    }
}
