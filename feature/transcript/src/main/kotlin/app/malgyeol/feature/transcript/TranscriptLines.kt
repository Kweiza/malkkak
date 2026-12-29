package app.malgyeol.feature.transcript

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.panel
import app.malgyeol.core.ui.panelSliceShape
import app.malgyeol.core.ui.speaker
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.R as UiR

/** 줄을 눌렀을 때 할 일. */
internal class LineActions(
    val onPlayFrom: (Long) -> Unit,
    val onMore: (TranscriptLine) -> Unit,
    /** 길게 눌러 고르기를 시작하거나, 고르는 중에 눌러 넣고 뺀다. */
    val onToggle: (TranscriptLine) -> Unit,
)

/** 글 위에 덧그리는 것. 여기의 값이 바뀌면 글을 다시 짜지 않고 다시 그리기만 한다. */
internal class LineMarks(val playing: State<PlayingPlace?>, val found: Map<Int, List<SearchMatch>>, val chosenMatch: SearchMatch?)

/** 목록의 한 칸. [isSelected] 가 null 이면 고르는 중이 아니다. */
@Composable
internal fun LineRow(
    row: TranscriptRow,
    index: Int,
    isFirst: Boolean,
    isLast: Boolean,
    isSelected: Boolean?,
    canEdit: Boolean,
    marks: LineMarks,
    follower: Follower,
    actions: LineActions,
) {
    val colors = MaterialTheme.colorScheme
    val line = row.line
    val isPlaying by remember(marks.playing, index) { derivedStateOf { marks.playing.value?.row == index } }
    Surface(
        Modifier.fillMaxWidth(),
        shape = panelSliceShape(isFirst, isLast),
        color = if (isSelected == true) colors.primaryContainer else colors.panel,
    ) {
        Row(
            Modifier
                .combinedClickable(
                    onClickLabel = stringResource(if (isSelected == null) R.string.transcript_play_from_here else R.string.transcript_select_toggle),
                    onLongClickLabel = stringResource(R.string.transcript_select_lines).takeIf { canEdit },
                    onLongClick = { actions.onToggle(line) }.takeIf { canEdit },
                    onClick = { if (isSelected == null) actions.onPlayFrom(row.startMillis) else actions.onToggle(line) },
                )
                .padding(start = if (isSelected == null) 20.dp else 4.dp, end = 4.dp),
        ) {
            if (isSelected != null) {
                Checkbox(isSelected, onCheckedChange = null, Modifier.padding(horizontal = 12.dp, vertical = 14.dp))
            }
            Column(
                Modifier
                    .weight(1f)
                    .padding(top = if (row.part == 0) 6.dp else 0.dp, bottom = if (isLast) 18.dp else if (row.isLastPart) 6.dp else 4.dp),
            ) {
                if (row.part == 0) {
                    LineHeader(line, isPlaying, onMore = { actions.onMore(line) }.takeIf { isSelected == null })
                }
                when {
                    line.isFailed -> LineNotice(stringResource(R.string.transcript_failed_line, clockText(line.endMillis)))
                    line.isRemoved -> LineNotice(stringResource(R.string.transcript_removed_line))
                    else -> LineText(row, index, isPlaying, isSelected != null, canEdit, marks, follower, actions)
                }
            }
        }
    }
}

@Composable
private fun LineNotice(text: String) = Text(
    text,
    Modifier.padding(end = 16.dp),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun LineHeader(line: TranscriptLine, isPlaying: Boolean, onMore: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val spokenTime = durationText(line.startMillis)
    Row(verticalAlignment = Alignment.CenterVertically) {
        FlowRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            line.speaker.takeUnless { line.isFailed }?.label()?.let {
                Text(it, style = MaterialTheme.typography.labelLarge, color = line.speaker.color())
            }
            Text(
                clockText(line.startMillis),
                Modifier.semantics { contentDescription = spokenTime },
                style = MaterialTheme.typography.bodyMedium.tabular,
                color = if (isPlaying) colors.tertiary else colors.onSurfaceVariant,
            )
            for (note in line.notes()) {
                Text(note, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
        if (onMore != null) {
            val description = stringResource(R.string.transcript_line_more, spokenTime)
            IconButton(onMore) { Icon(painterResource(UiR.drawable.ic_more), description, tint = colors.onSurfaceVariant) }
        }
    }
}

/** 이름과 시각 옆에 작게 적는 것: 누구와 겹쳐 말했나, 사람이 고쳤나. */
@Composable
private fun TranscriptLine.notes(): List<String> {
    val others = remember(this) { words.filter { it.isOverlapped }.map { it.otherSpeaker }.distinct() }
    val names = others.filterNotNull().map { it.label() }
    return listOfNotNull(
        when {
            others.isEmpty() -> null
            names.isEmpty() -> stringResource(R.string.transcript_overlapped)
            else -> stringResource(R.string.transcript_overlapped_with, names.joinToString(", "))
        },
        stringResource(R.string.transcript_edited).takeIf { isTextEdited && !isRemoved },
    )
}

@Composable
private fun LineText(
    row: TranscriptRow,
    index: Int,
    isPlaying: Boolean,
    isSelecting: Boolean,
    canEdit: Boolean,
    marks: LineMarks,
    follower: Follower,
    actions: LineActions,
) {
    val colors = MaterialTheme.colorScheme
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val current by rememberUpdatedState(actions)
    val found = marks.found[index].orEmpty()
    val uncertain = stringResource(R.string.transcript_spoken_uncertain)
    val hasDim = remember(row) { row.spans.any { row.line.isDim(it.span) } }

    if (isPlaying) {
        LaunchedEffect(row.key, follower) {
            snapshotFlow { marks.playing.value?.takeIf { it.row == index }?.span to layout }.collect { (span, result) ->
                val from = row.spans.getOrNull(span ?: return@collect)?.start ?: return@collect
                if (result == null || from >= result.layoutInput.text.length) return@collect
                val textLine = result.getLineForOffset(from)
                place?.let { follower.keepVisible(it, result.getLineTop(textLine), result.getLineBottom(textLine)) }
            }
        }
    }
    Text(
        text = remember(row, colors) { row.marked(colors.onSurfaceVariant) },
        modifier = Modifier
            .padding(end = 16.dp)
            .onPlaced { place = it }
            .drawBehind {
                val result = layout?.takeIf { it.layoutInput.text.text == row.text } ?: return@drawBehind
                for (match in found) {
                    mark(result, match.start, match.end, if (match == marks.chosenMatch) colors.outline.copy(alpha = 0.55f) else colors.surfaceVariant)
                }
                val now = marks.playing.value?.takeIf { it.row == index }?.span ?: return@drawBehind
                row.spans.getOrNull(now)?.let { mark(result, it.start, it.end, colors.tertiaryContainer) }
            }
            .semantics { if (hasDim) stateDescription = uncertain }
            .pointerInput(row, isSelecting, canEdit) {
                detectTapGestures(
                    onLongPress = { if (canEdit) current.onToggle(row.line) },
                    onTap = { tap ->
                        if (isSelecting) return@detectTapGestures current.onToggle(row.line)
                        current.onPlayFrom(layout?.getOffsetForPosition(tap)?.let(row::startOf) ?: row.startMillis)
                    },
                )
            },
        onTextLayout = { layout = it },
        style = MaterialTheme.typography.bodyLarge,
    )
}

/** 누른 글자의 토막이 시작하는 때. 시각이 없는 글이면 그 앞에서 가장 가까운 토막의 시각으로 간다. */
internal fun TranscriptRow.startOf(offset: Int): Long {
    val pressed = spans.indexOfLast { it.start <= offset }
    return spans.take(pressed + 1).lastOrNull { it.span.time != null }?.span?.time?.startMillis ?: startMillis
}

private fun DrawScope.mark(layout: TextLayoutResult, start: Int, end: Int, color: Color) {
    if (start >= end || end > layout.layoutInput.text.length) return
    val margin = 2.dp.toPx()
    for (line in layout.getLineForOffset(start)..layout.getLineForOffset(end - 1)) {
        val from = maxOf(start, layout.getLineStart(line))
        val to = minOf(end, layout.getLineEnd(line, visibleEnd = true))
        if (from >= to) continue
        val left = layout.getBoundingBox(from).left - margin
        val right = layout.getBoundingBox(to - 1).right + margin
        val top = layout.getLineTop(line)
        drawRoundRect(color, Offset(left, top), Size(right - left, layout.getLineBottom(line) - top), CornerRadius(6.dp.toPx()))
    }
}

/** 글에 쓰인 표시가 무슨 뜻인지. 표시가 없으면 아무 말도 하지 않는다. */
@Composable
internal fun Legend(page: TranscriptPage) {
    val notes = listOfNotNull(
        R.string.transcript_legend_uncertain.takeIf { page.hasUncertain },
        R.string.transcript_legend_overlapped.takeIf { page.hasOverlap },
    )
    if (notes.isEmpty()) return
    Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (note in notes) {
            Text(
                stringResource(note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 화자를 나누기 전이면 null. 확실하지 않은 사람을 확정된 이름만으로 부르지 않는다. */
@Composable
internal fun LineSpeaker.label(): String? = when (this) {
    LineSpeaker.Pending -> null
    LineSpeaker.Unknown -> stringResource(R.string.transcript_speaker_unknown)
    is LineSpeaker.Likely -> stringResource(R.string.transcript_speaker_likely, speaker.label())
    is LineSpeaker.Known -> speaker.label()
}

@Composable
internal fun Speaker.label(): String = name ?: stringResource(R.string.transcript_speaker, number)

/** 화자의 색은 확정일 때만 쓴다. */
@Composable
private fun LineSpeaker.color(): Color = when (this) {
    is LineSpeaker.Known -> MaterialTheme.colorScheme.speaker(speaker.number)
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun TranscriptRow.marked(dim: Color): AnnotatedString = AnnotatedString(
    text,
    spans.mapNotNull {
        val isDim = line.isDim(it.span)
        if (!isDim && !it.span.isOverlapped) return@mapNotNull null
        val style = SpanStyle(
            color = if (isDim) dim else Color.Unspecified,
            textDecoration = if (it.span.isOverlapped) TextDecoration.Underline else null,
        )
        AnnotatedString.Range(style, it.start, it.end)
    },
)
