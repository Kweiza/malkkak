package app.malgyeol.feature.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.malgyeol.core.common.clockText
import app.malgyeol.core.common.text.TextPlace
import app.malgyeol.core.common.text.findText
import app.malgyeol.core.database.model.FoundLine
import app.malgyeol.core.database.model.FoundLines
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.processing.label
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.tabular

/** 모든 녹음에서 [query] 를 찾은 것. */
data class Findings(val query: String, val lines: Map<String, FoundLines>) {
    /** 제목에 있거나 전사한 글에 있다. */
    fun has(recording: Recording): Boolean = recording.id in lines || findText(recording.title, query).isNotEmpty()
}

/** 목록의 한 줄. 찾는 동안에는 녹음 아래에 찾은 줄이 이어진다. */
internal sealed interface HomeRow {
    val key: String

    data class Of(val recording: Recording, val titlePlaces: List<TextPlace> = emptyList()) : HomeRow {
        override val key get() = recording.id
    }

    data class Line(val recordingId: String, val line: FoundLine) : HomeRow {
        override val key get() = "$recordingId/${line.id}"
    }

    /** @property count 아직 보이지 않은 줄의 수. */
    data class More(val recording: Recording, val count: Int) : HomeRow {
        override val key get() = "${recording.id}/more"
    }
}

internal fun List<Recording>.toRows(findings: Findings?): List<HomeRow> = flatMap { recording ->
    if (findings == null) return@flatMap listOf(HomeRow.Of(recording))
    val found = findings.lines[recording.id]
    val lines = found?.lines.orEmpty()
    val hidden = (found?.total ?: 0) - lines.size
    listOf(HomeRow.Of(recording, findText(recording.title, findings.query))) +
        lines.map { HomeRow.Line(recording.id, it) } +
        listOfNotNull(HomeRow.More(recording, hidden).takeIf { hidden > 0 })
}

/** 긴 줄에서 찾은 말과 그 둘레. [places] 는 [text] 안의 자리다. */
internal data class Excerpt(val text: String, val places: List<TextPlace>)

/** 처음 나온 [query] 가 첫머리에 보이도록 앞을 낱말 사이에서 잘라 낸다. 뒤는 화면이 넘치는 만큼 자른다. */
internal fun excerptOf(text: String, query: String): Excerpt {
    val places = findText(text, query)
    val first = places.firstOrNull()?.start ?: 0
    val earliest = first - LETTERS_BEFORE
    if (earliest <= 0) return Excerpt(text, places)
    val space = text.indexOf(' ', earliest)
    // 앞에 빈칸이 없으면 낱말 가운데라도 자른다.
    val from = if (space in 0..<first) space + 1 else earliest
    val moved = CUT.length - from
    return Excerpt(CUT + text.substring(from), places.map { TextPlace(it.start + moved, it.end + moved) })
}

private const val LETTERS_BEFORE = 16
private const val CUT = "… "

/**
 * 찾은 줄 하나: 누가, 언제, 앞뒤 글.
 *
 * @param isEnd 이 녹음에서 찾은 마지막 줄. 다음 녹음과 떨어지게 아래를 더 띄운다.
 */
@Composable
internal fun FoundLineRow(line: FoundLine, query: String, isEnd: Boolean, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val excerpt = remember(line, query) { excerptOf(line.text, query) }
    val speaker = line.speaker.label(LocalResources.current)
    val spokenTime = durationText(line.startMillis)
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.home_found_open), onClick = onOpen)
            .padding(start = PanelPadding, top = 8.dp, end = PanelPadding, bottom = if (isEnd) 16.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (speaker != null) Text(speaker, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
            Text(
                clockText(line.startMillis),
                Modifier.semantics { contentDescription = spokenTime },
                style = MaterialTheme.typography.bodyMedium.tabular,
                color = colors.onSurfaceVariant,
            )
        }
        MarkedText(excerpt.text, excerpt.places, MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun MoreLinesRow(title: String, count: Int, onExpand: () -> Unit) {
    val spoken = stringResource(R.string.home_found_more_of, title, count)
    Text(
        stringResource(R.string.home_found_more, count),
        Modifier
            .fillMaxWidth()
            .semantics { contentDescription = spoken }
            .clickable(onClick = onExpand)
            .heightIn(min = 48.dp)
            .wrapContentHeight(Alignment.CenterVertically)
            .padding(horizontal = PanelPadding),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

/**
 * 두 줄까지 보이는 글. 찾은 말은 결과 화면과 같은 바탕색으로 칠하고, 색만으로 알리지 않게 굵게도 쓴다.
 *
 * 줄여서 가려진 말은 칠하지 않는다. 칠하면 끝의 「…」 가 찾은 말처럼 보인다.
 */
@Composable
internal fun MarkedText(text: String, places: List<TextPlace>, style: TextStyle) {
    val mark = SpanStyle(fontWeight = FontWeight.Bold, background = MaterialTheme.colorScheme.surfaceVariant)
    var shownEnd by remember(text, places) { mutableIntStateOf(text.length) }
    val marked = remember(text, places, mark, shownEnd) {
        AnnotatedString(text, places.filter { it.end <= shownEnd }.map { AnnotatedString.Range(mark, it.start, it.end) })
    }
    Text(
        marked,
        style = style,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        // 굵은 글씨가 빠지면 더 들어갈 수 있다. 다시 늘리면 칠했다 지웠다를 되풀이한다.
        onTextLayout = { if (it.hasVisualOverflow) shownEnd = minOf(shownEnd, it.getLineEnd(it.lineCount - 1, visibleEnd = true)) },
    )
}
