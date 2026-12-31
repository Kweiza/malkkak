package app.malgyeol.feature.transcript

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.model.LineChange
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.processing.label
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.PanelSlice
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.panel
import app.malgyeol.core.ui.speaker
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.R as UiR

/** 줄을 눌렀을 때 할 일. */
internal class LineActions(
    val onPlayFrom: (Long) -> Unit,
    val onMore: (TranscriptLine) -> Unit,
    /** 길게 눌러 고르기를 시작하거나, 고르는 중에 눌러 넣고 뺀다. */
    val onToggle: (TranscriptLine) -> Unit,
    /** 자주 쓰는 단어로 바꿔 적은 곳을 눌렀다. */
    val onWord: (LineChange) -> Unit,
    /** 칸에 든 바꿔 적은 곳을 모두 본다. 글 속의 낱말을 따로 누를 수 없는 TalkBack 에서 쓴다. */
    val onWords: (TranscriptRow) -> Unit,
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
    isNewSpeaker: Boolean,
    isSelected: Boolean?,
    canEdit: Boolean,
    marks: LineMarks,
    follower: Follower,
    actions: LineActions,
) {
    val colors = MaterialTheme.colorScheme
    val line = row.line
    val isPlaying by remember(marks.playing, index) { derivedStateOf { marks.playing.value?.row == index } }
    val above = if (row.part > 0) 0.dp else if (isNewSpeaker) 16.dp else 8.dp
    val press = when (isSelected) {
        null -> R.string.transcript_play_from_here
        true -> R.string.transcript_select_remove
        false -> R.string.transcript_select_add
    }
    // 이름이 같은 작업은 첫째 것만 불리고 서른둘부터는 앱이 튕긴다. 낱말마다 달지 않고 하나로 묶는다.
    val showWords = stringResource(R.string.transcript_words_shown, row.words.size)
    PanelSlice(isFirst, isLast, color = if (isSelected == true) colors.primaryContainer else colors.panel, hasDivider = false) {
        Box {
            Row(
                Modifier
                    .combinedClickable(
                        onClickLabel = stringResource(press),
                        onLongClickLabel = stringResource(R.string.transcript_select_lines).takeIf { canEdit },
                        onLongClick = { actions.onToggle(line) }.takeIf { canEdit },
                        onClick = { if (isSelected == null) actions.onPlayFrom(row.startMillis) else actions.onToggle(line) },
                    )
                    .semantics {
                        if (isSelected == null && row.words.isNotEmpty()) {
                            customActions = listOf(CustomAccessibilityAction(showWords) { actions.onWords(row); true })
                        }
                        if (isSelected != null) {
                            role = Role.Checkbox
                            toggleableState = ToggleableState(isSelected)
                        }
                    }
                    .padding(start = if (isSelected == null) PanelPadding else 4.dp, end = 4.dp),
            ) {
                if (isSelected != null) {
                    Checkbox(isSelected, onCheckedChange = null, Modifier.padding(start = 12.dp, end = 12.dp, top = above))
                }
                Column(
                    Modifier
                        .weight(1f)
                        .padding(top = above, bottom = if (isLast) 20.dp else if (row.isLastPart) 8.dp else 4.dp),
                ) {
                    if (row.part == 0) {
                        LineHeader(line, isPlaying, Modifier.padding(end = if (isSelected == null) MORE_WIDTH else 16.dp, bottom = 4.dp))
                    }
                    when {
                        line.isFailed -> LineNotice(stringResource(R.string.transcript_failed_line, clockText(line.endMillis)))
                        line.isRemoved -> LineNotice(stringResource(R.string.transcript_removed_line))
                        else -> LineText(row, index, isPlaying, isSelected != null, canEdit, marks, follower, actions)
                    }
                }
            }
            // 이름 줄보다 큰 단추를 줄 위에 겹쳐 놓는다. 이름 줄에 넣으면 줄마다 단추 높이만큼 벌어진다.
            if (row.part == 0 && isSelected == null) {
                // 이름 줄 가운데에 오게 옮긴다. 묶음 위로 나간 자리는 눌리지 않으므로 위로는 그림만 옮긴다.
                val lift = above - 14.dp
                IconButton({ actions.onMore(line) }, Modifier.align(Alignment.TopEnd).padding(end = 4.dp).offset(y = maxOf(lift, 0.dp))) {
                    Icon(
                        painterResource(UiR.drawable.ic_more),
                        stringResource(R.string.transcript_line_more, durationText(line.startMillis)),
                        Modifier.offset(y = minOf(lift, 0.dp)),
                        tint = colors.onSurfaceVariant,
                    )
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

private val MORE_WIDTH = 48.dp

@Composable
private fun LineHeader(line: TranscriptLine, isPlaying: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val spokenTime = durationText(line.startMillis)
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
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
    val spoken = row.spokenMarks()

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
            .drawBehind {
                val result = layout?.takeIf { it.layoutInput.text.text == row.text } ?: return@drawBehind
                for (word in row.words) dots(result, word.start, word.end, colors.onSurfaceVariant)
            }
            .semantics { if (spoken.isNotEmpty()) stateDescription = spoken }
            .pointerInput(row, isSelecting, canEdit) {
                detectTapGestures(
                    onLongPress = { if (canEdit) current.onToggle(row.line) },
                    onTap = { tap ->
                        if (isSelecting) return@detectTapGestures current.onToggle(row.line)
                        val word = layout?.let { shown -> row.words.find { word -> shown.boxes(word.start, word.end, margin = 4.dp.toPx()).any { tap in it } } }
                        if (word != null) return@detectTapGestures current.onWord(word.change)
                        current.onPlayFrom(layout?.getOffsetForPosition(tap)?.let(row::startOf) ?: row.startMillis)
                    },
                )
            },
        onTextLayout = { layout = it },
        style = MaterialTheme.typography.bodyLarge,
    )
}

/** 글자의 모양으로만 보이는 것을 TalkBack 이 읽을 말로. 없으면 빈 글이다. */
@Composable
private fun TranscriptRow.spokenMarks(): String {
    val hasDim = remember(this) { spans.any { line.isDim(it.span) } }
    return listOfNotNull(
        stringResource(R.string.transcript_spoken_uncertain).takeIf { hasDim },
        when (recovered) {
            emptyList<String>() -> null
            listOf(text) -> stringResource(R.string.transcript_spoken_recovered_all)
            else -> stringResource(R.string.transcript_spoken_recovered, recovered.joinToString(", "))
        },
    ).joinToString(". ")
}

/** 누른 글자의 토막이 시작하는 때. 시각이 없는 글이면 그 앞에서 가장 가까운 토막의 시각으로 간다. */
internal fun TranscriptRow.startOf(offset: Int): Long {
    val pressed = spans.indexOfLast { it.start <= offset }
    return spans.take(pressed + 1).lastOrNull { it.span.time != null }?.span?.time?.startMillis ?: startMillis
}

private fun DrawScope.mark(layout: TextLayoutResult, start: Int, end: Int, color: Color) {
    for (box in layout.boxes(start, end, margin = 2.dp.toPx())) drawRoundRect(color, box.topLeft, box.size, CornerRadius(6.dp.toPx()))
}

/** 글자 아래의 점선. 함께 말한 부분의 밑줄과 모양이 다르고, 둘이 겹쳐도 보이게 그보다 아래에 긋는다. */
private fun DrawScope.dots(layout: TextLayoutResult, start: Int, end: Int, color: Color) {
    val dot = 2.dp.toPx()
    val effect = PathEffect.dashPathEffect(floatArrayOf(0f, dot * 2))
    for (box in layout.boxes(start, end)) {
        val y = box.bottom - dot
        drawLine(color, Offset(box.left + dot / 2, y), Offset(box.right, y), dot, StrokeCap.Round, effect)
    }
}

/** [start] 부터 [end] 앞까지가 놓인 자리. 줄이 바뀌면 줄마다 하나씩이다. */
private fun TextLayoutResult.boxes(start: Int, end: Int, margin: Float = 0f): List<Rect> {
    if (start >= end || end > layoutInput.text.length) return emptyList()
    return (getLineForOffset(start)..getLineForOffset(end - 1)).mapNotNull { line ->
        val from = maxOf(start, getLineStart(line))
        val to = minOf(end, getLineEnd(line, visibleEnd = true))
        if (from >= to) null
        else Rect(getBoundingBox(from).left - margin, getLineTop(line), getBoundingBox(to - 1).right + margin, getLineBottom(line))
    }
}

/** 글에 쓰인 표시가 무슨 뜻인지. 표시가 없으면 아무 말도 하지 않는다. */
@Composable
internal fun Legend(page: TranscriptPage) {
    val notes = listOfNotNull(
        R.string.transcript_legend_words.takeIf { page.hasWords },
        R.string.transcript_legend_uncertain.takeIf { page.hasUncertain },
        R.string.transcript_legend_overlapped.takeIf { page.hasOverlap },
        R.string.transcript_legend_recovered.takeIf { page.hasRecovered },
    )
    if (notes.isEmpty()) return
    Column(Modifier.padding(start = PanelPadding, end = PanelPadding, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (note in notes) {
            Text(
                stringResource(note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun LineSpeaker.label(): String? = label(LocalResources.current)

@Composable
internal fun Speaker?.label(): String = label(LocalResources.current)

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
        if (!isDim && !it.span.isOverlapped && !it.span.isRecovered) return@mapNotNull null
        val style = SpanStyle(
            color = if (isDim) dim else Color.Unspecified,
            fontStyle = if (it.span.isRecovered) FontStyle.Italic else null,
            textDecoration = if (it.span.isOverlapped) TextDecoration.Underline else null,
        )
        AnnotatedString.Range(style, it.start, it.end)
    },
)
