package app.malgyeol.feature.transcript

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.LineWord
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.ui.panel
import app.malgyeol.core.ui.panelSliceShape
import app.malgyeol.core.ui.tabular

/** 몇 시간짜리 전사는 몇천 줄이라, 보이는 줄만 그린다. */
internal fun LazyListScope.transcriptLines(lines: List<TranscriptLine>, playingId: Long?, onSeek: (Long) -> Unit) {
    itemsIndexed(lines, key = { _, line -> "line${line.id}" }, contentType = { _, _ -> "line" }) { i, line ->
        LineRow(line, isPlaying = line.id == playingId, isFirst = i == 0, isLast = i == lines.lastIndex, onSeek)
    }
}

@Composable
private fun LineRow(line: TranscriptLine, isPlaying: Boolean, isFirst: Boolean, isLast: Boolean, onSeek: (Long) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = panelSliceShape(isFirst, isLast), color = colors.panel) {
        Column(
            Modifier
                .clickable { onSeek(line.startMillis) }
                .padding(horizontal = 20.dp)
                .padding(top = if (isFirst) 18.dp else 10.dp, bottom = if (isLast) 18.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                line.speaker.takeUnless { line.isFailed }?.label()?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (line.speaker is LineSpeaker.Known) colors.onSurface else colors.onSurfaceVariant,
                    )
                }
                Text(
                    clockText(line.startMillis),
                    style = MaterialTheme.typography.bodyMedium.tabular,
                    color = if (isPlaying) colors.tertiary else colors.onSurfaceVariant,
                )
            }
            if (line.isFailed) {
                Text(
                    stringResource(R.string.transcript_failed_line, clockText(line.endMillis)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            } else {
                Text(remember(line, colors) { line.marked(colors.onSurfaceVariant) }, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** 글에 쓰인 표시가 무슨 뜻인지. 표시가 없으면 아무 말도 하지 않는다. */
@Composable
internal fun Legend(lines: List<TranscriptLine>) {
    val notes = remember(lines) {
        listOfNotNull(
            R.string.transcript_legend_uncertain.takeIf { lines.any { line -> line.shownWords.any(line::isDim) } },
            R.string.transcript_legend_overlapped.takeIf { lines.any { line -> line.shownWords.any(LineWord::isOverlapped) } },
        )
    }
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
private fun LineSpeaker.label(): String? = when (this) {
    LineSpeaker.Pending -> null
    LineSpeaker.Unknown -> stringResource(R.string.transcript_speaker_unknown)
    is LineSpeaker.Likely -> stringResource(R.string.transcript_speaker_likely, speaker.label())
    is LineSpeaker.Known -> speaker.label()
}

@Composable
private fun Speaker.label(): String = name ?: stringResource(R.string.transcript_speaker, number)

/** 글과 단어가 어긋나면(사람이 고쳤거나 시각을 못 맞춘 구간) 표시할 자리를 알 수 없다. */
private val TranscriptLine.shownWords: List<LineWord>
    get() = words.takeIf { it.isNotEmpty() && text == it.joinToString(" ", transform = LineWord::text) }.orEmpty()

/** 줄의 화자가 확정일 때만 흐리게 한다. 아니면 이름 자리가 이미 말한다. */
private fun TranscriptLine.isDim(word: LineWord) = word.isSpeakerUncertain && speaker is LineSpeaker.Known

private fun TranscriptLine.marked(dim: Color): AnnotatedString {
    val shown = shownWords
    if (shown.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        shown.forEachIndexed { i, word ->
            if (i > 0) append(' ')
            val style = SpanStyle(
                color = if (isDim(word)) dim else Color.Unspecified,
                textDecoration = if (word.isOverlapped) TextDecoration.Underline else null,
            )
            withStyle(style) { append(word.text) }
        }
    }
}

/** 재생 위치에서 마지막으로 시작한 줄. */
internal fun List<TranscriptLine>.at(positionMillis: Long): TranscriptLine? {
    // 0 을 돌려주지 않으므로 언제나 「끼워 넣을 자리」, 곧 위치 뒤에 시작하는 첫 줄이 나온다.
    val next = -binarySearch { if (it.startMillis <= positionMillis) -1 else 1 } - 1
    return getOrNull(next - 1)
}
