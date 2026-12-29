package app.malgyeol.feature.transcript

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.model.Gap
import app.malgyeol.core.database.model.GapKind
import app.malgyeol.core.database.model.Marker
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.currentLocale
import app.malgyeol.core.ui.dateText
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.timeText
import app.malgyeol.core.ui.toLocalDateTime
import app.malgyeol.core.ui.R as UiR

@Composable
internal fun Heading(recording: Recording) {
    val locale = currentLocale()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val startedAt = recording.createdAt.toLocalDateTime()
    val facts = listOfNotNull(
        durationText(recording.durationMillis),
        recording.inputName,
        // 가져온 파일은 원래 압축된 소리였을 수 있다. 어떤 형식이었는지는 inputName 에 있다.
        if (recording.isImported) null else stringResource(R.string.transcript_format, recording.sampleRateHz / 1000),
    )
    Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(recording.title, style = MaterialTheme.typography.headlineSmall)
        Text(
            "${startedAt.dateText(locale)} ${startedAt.timeText(locale)}",
            color = muted, style = MaterialTheme.typography.bodyMedium,
        )
        Text(facts.joinToString(" · "), color = muted, style = MaterialTheme.typography.bodyMedium)
        val notice = when {
            recording.state == RecordingState.RECORDING -> R.string.transcript_unfinished
            recording.isRecovered -> R.string.transcript_recovered
            else -> null
        }
        if (notice != null) Text(stringResource(notice), style = MaterialTheme.typography.bodyMedium)
    }
}

/** 전사가 몇천 줄이면 그 아래의 것은 찾아가기 어렵다. 그래서 글보다 위에 두고, 많으면 접어 둔다. */
@Composable
internal fun Markers(markers: List<Marker>, onOpen: (Marker) -> Unit, onDelete: (Marker) -> Unit) = Folded(
    stringResource(R.string.transcript_section_markers), markers,
) { MarkerRow(it, onClick = { onOpen(it) }, onDelete = { onDelete(it) }) }

@Composable
internal fun Gaps(gaps: List<Gap>) = Folded(stringResource(R.string.transcript_section_gaps), gaps) { GapRow(it) }

@Composable
private fun <T> Folded(title: String, items: List<T>, row: @Composable (T) -> Unit) {
    if (items.isEmpty()) return
    var isOpen by rememberSaveable { mutableStateOf(false) }
    SectionTitle(title)
    Panel {
        for (item in if (isOpen) items else items.take(FEW)) row(item)
        if (items.size > FEW && !isOpen) {
            TextButton({ isOpen = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.transcript_show_all, items.size)) }
        }
    }
}

private const val FEW = 3

@Composable
private fun MarkerRow(marker: Marker, onClick: () -> Unit, onDelete: () -> Unit) {
    val time = clockText(marker.positionMillis)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(start = 20.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(time, style = MaterialTheme.typography.bodyLarge.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            marker.text ?: stringResource(R.string.transcript_marker_bookmark),
            Modifier.weight(1f).padding(vertical = 12.dp),
            style = MaterialTheme.typography.bodyLarge,
        )
        IconButton(onDelete) {
            Icon(
                painterResource(UiR.drawable.ic_close),
                stringResource(R.string.transcript_marker_delete, time),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun GapRow(gap: Gap) {
    val length = if (gap.lostMillis < 1000) stringResource(R.string.transcript_gap_short) else durationText(gap.lostMillis)
    val reason = when (gap.kind) {
        GapKind.USER_PAUSE -> R.string.transcript_gap_pause
        GapKind.SILENCED_BY_SYSTEM -> R.string.transcript_gap_silenced
        GapKind.DEVICE_LOST -> R.string.transcript_gap_device_lost
        GapKind.OVERRUN -> R.string.transcript_gap_overrun
        GapKind.SOURCE_CUT -> if (gap.lostMillis > 0) R.string.transcript_gap_source_cut else R.string.transcript_gap_source_broken
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            clockText(gap.positionMillis),
            style = MaterialTheme.typography.bodyLarge.tabular,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(stringResource(reason, length), style = MaterialTheme.typography.bodyLarge)
    }
}
