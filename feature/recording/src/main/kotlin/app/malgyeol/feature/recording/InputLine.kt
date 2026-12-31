package app.malgyeol.feature.recording

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.malgyeol.core.audio.capture.CaptureMeter
import app.malgyeol.core.audio.recorder.RecorderState
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.R as UiR

/**
 * 마이크, 입력 크기, 남은 공간. 문제가 있을 때만 글이 길어진다.
 *
 * @param hasTrash 공간이 모자랄 때 휴지통을 비우라고 권한다.
 */
@Composable
internal fun InputLine(active: RecorderState.Active?, meter: CaptureMeter, hasTrash: Boolean, onPickMicrophone: () -> Unit) {
    val microphone = active?.microphone
    val name = microphone?.name ?: stringResource((microphone?.kind).orBuiltIn().label())
    val change = stringResource(R.string.recording_microphone_change, name)
    val isDead = active.isRunning && active?.status?.isInputDead == true
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(
            onPickMicrophone,
            Modifier.weight(1f, fill = false).semantics { contentDescription = change },
            enabled = active != null,
            contentPadding = PaddingValues(start = PanelPadding, end = 12.dp),
        ) {
            Icon(painterResource(microphone?.kind.orBuiltIn().icon()), null, Modifier.size(20.dp))
            Text(name, Modifier.padding(horizontal = 6.dp).weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(painterResource(UiR.drawable.ic_expand_more), null, Modifier.size(20.dp))
        }
        // 멈춘 동안에는 재지 않는다. 마지막 값을 보이면 지금 소리가 작은 것처럼 읽힌다.
        if (active.isRunning && !isDead) LevelBar(meter)
    }
    val remaining = meter.remainingMillis
    val (message, isWarning) = when {
        isDead -> stringResource(R.string.recording_level_dead) to true
        remaining == null -> "" to false
        active?.status?.isStorageLow == true ->
            stringResource(
                if (hasTrash) R.string.recording_storage_low_trash else R.string.recording_storage_low, durationText(remaining),
            ) to true
        else -> stringResource(R.string.recording_storage_remaining, durationText(remaining)) to false
    }
    Text(
        message,
        // 화면을 보지 않고 녹음하는 사람도 소리가 끊긴 것을 바로 알아야 한다.
        Modifier.fillMaxWidth().semantics { if (isWarning) liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = PanelPadding).heightIn(min = 20.dp),
        color = if (isWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun LevelBar(meter: CaptureMeter) {
    val verdict = InputVerdict.of(meter)
    val text = stringResource(verdict.label)
    val description = stringResource(R.string.recording_level_description, text)
    val track = MaterialTheme.colorScheme.surfaceVariant
    val fill =
        if (verdict == InputVerdict.CLIPPING) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.clearAndSetSemantics { contentDescription = description }.padding(end = PanelPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Canvas(Modifier.width(88.dp).height(6.dp).clip(CircleShape)) {
            drawRect(track)
            drawRect(fill, size = size.copy(width = size.width * meter.level.waveformHeight()))
        }
    }
}
