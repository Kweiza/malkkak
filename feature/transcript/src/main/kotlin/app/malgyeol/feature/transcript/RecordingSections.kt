package app.malgyeol.feature.transcript

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.model.Gap
import app.malgyeol.core.database.model.GapKind
import app.malgyeol.core.database.model.Marker
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.PanelDivider
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.currentLocale
import app.malgyeol.core.ui.dateText
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.timeText
import app.malgyeol.core.ui.toLocalDateTime
import app.malgyeol.core.ui.R as UiR

@Composable
internal fun Heading(recording: Recording, onTitleHeight: (Int) -> Unit) {
    val locale = currentLocale()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val startedAt = recording.createdAt.toLocalDateTime()
    val facts = listOfNotNull(
        durationText(recording.durationMillis),
        recording.inputName,
        // 가져온 파일은 원래 압축된 소리였을 수 있다. 어떤 형식이었는지는 inputName 에 있다.
        if (recording.isImported) null else stringResource(R.string.transcript_format, recording.sampleRateHz / 1000),
    )
    Column(Modifier.padding(horizontal = PanelPadding), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(recording.title, Modifier.onSizeChanged { onTitleHeight(it.height) }, style = MaterialTheme.typography.headlineSmall)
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

/**
 * 북마크, 메모, 소리가 비어 있는 곳. 전사가 몇천 줄이면 그 아래의 것은 찾아가기 어려워 글보다 위에 둔다.
 *
 * @param isBrief 아래에 읽을 글이 있다. 글이 첫 화면에 보이도록 이름과 수만 남기고 접어 둔다.
 */
@Composable
internal fun MarkedPlaces(markers: List<Marker>, gaps: List<Gap>, isBrief: Boolean, onOpen: ((Marker) -> Unit)?, onDelete: (Marker) -> Unit) {
    val marked = Places(stringResource(R.string.transcript_section_markers), markers) { marker ->
        MarkerRow(marker, onOpen?.let { { it(marker) } }, { onDelete(marker) })
    }
    val missing = Places(stringResource(R.string.transcript_section_gaps), gaps) { GapRow(it) }
    val shown = listOf(marked, missing).filter { it.count > 0 }
    if (shown.isEmpty()) return
    if (isBrief) {
        Panel(Modifier.padding(top = 12.dp)) { DividedRows(shown) { Folded(it) } }
    } else {
        for (places in shown) FirstFew(places)
    }
}

/** 이름 붙은 자리들. [row] 는 그 가운데 몇 번째 줄을 그린다. */
private class Places(val title: String, val count: Int, val row: @Composable (Int) -> Unit)

private fun <T> Places(title: String, items: List<T>, row: @Composable (T) -> Unit) = Places(title, items.size) { row(items[it]) }

@Composable
private fun ColumnScope.Folded(places: Places) {
    var isOpen by rememberSaveable(places.title) { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .clickable(
                onClickLabel = stringResource(if (isOpen) R.string.transcript_fold else R.string.transcript_unfold),
                role = Role.Button,
            ) { isOpen = !isOpen }
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = PanelPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(places.title, style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.transcript_count, places.count),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = muted,
        )
        val turn by animateFloatAsState(if (isOpen) 180f else 0f, label = "fold")
        Icon(painterResource(UiR.drawable.ic_expand_more), contentDescription = null, Modifier.graphicsLayer { rotationZ = turn }, tint = muted)
    }
    AnimatedVisibility(isOpen) { Column { DividedRows((0 until places.count).toList()) { places.row(it) } } }
}

@Composable
private fun FirstFew(places: Places) {
    var isAll by rememberSaveable(places.title) { mutableStateOf(false) }
    SectionTitle(places.title)
    Panel {
        DividedRows((0 until if (isAll) places.count else minOf(places.count, FEW)).toList()) { places.row(it) }
        if (places.count > FEW && !isAll) {
            TextButton({ isAll = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.transcript_show_all, places.count)) }
        }
    }
}

@Composable
private fun <T> DividedRows(items: List<T>, row: @Composable (T) -> Unit) = items.forEachIndexed { i, item ->
    if (i > 0) PanelDivider()
    row(item)
}

private const val FEW = 3

@Composable
private fun MarkerRow(marker: Marker, onClick: (() -> Unit)?, onDelete: () -> Unit) {
    val time = clockText(marker.positionMillis)
    Row(
        (if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = PanelPadding, end = 4.dp),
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
                stringResource(if (marker.text == null) R.string.transcript_bookmark_delete else R.string.transcript_memo_delete, time),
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
        Modifier.fillMaxWidth().padding(horizontal = PanelPadding, vertical = 12.dp),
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
