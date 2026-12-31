package app.malgyeol.feature.transcript

import app.malgyeol.core.common.text.findText
import app.malgyeol.core.database.model.LineChange
import app.malgyeol.core.database.model.LineSpan
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.Transcript
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.database.model.person
import app.malgyeol.core.database.model.spans

/** 목록의 한 칸. 한 사람이 몇 분씩 이어 말한 줄은 여러 칸으로 나눠, 한 칸을 그리는 일이 길어지지 않게 한다. */
internal data class TranscriptRow(
    val line: TranscriptLine,
    /** 줄의 몇 번째 칸인가. */
    val part: Int,
    val isLastPart: Boolean,
    val text: String,
    /** 이 칸의 글이 줄의 글에서 시작하는 자리. */
    val textStart: Int,
    val spans: List<RowSpan>,
    val words: List<RowWord>,
    val startMillis: Long,
) {
    val key: String = "${line.id}-$part"

    /** 다시 들어 되찾은 말. 이어진 낱말은 한 덩어리다. */
    val recovered: List<String> = buildList {
        var at = 0
        while (at < spans.size) {
            val end = (at until spans.size).firstOrNull { !spans[it].span.isRecovered } ?: spans.size
            if (end > at) add(text.substring(spans[at].start, spans[end - 1].end))
            at = end + 1
        }
    }
}

/** [start] 부터 [end] 앞까지가 칸의 글에서 이 토막의 자리다. */
internal data class RowSpan(val start: Int, val end: Int, val span: LineSpan)

/** 자주 쓰는 단어로 바꿔 적은 곳. 칸의 글에서 [start] 부터 [end] 앞까지다. */
internal data class RowWord(val start: Int, val end: Int, val change: LineChange)

/** 지금 들리는 곳. 토막 사이의 침묵이면 [span] 이 null 이다. */
internal data class PlayingPlace(val row: Int, val span: Int?)

internal data class SearchMatch(val row: Int, val start: Int, val end: Int)

/** [speaker] 가 null 이면 화자를 모르는 줄을 모은 것이다. */
internal data class SpeakerShare(
    val speaker: Speaker?,
    val lineCount: Int,
    val talkMillis: Long,
    /** 그 가운데 화자가 확실하지 않은 만큼. */
    val likelyMillis: Long,
)

/** 화면이 그릴 꼴로 미리 셈해 둔 전사. 몇 시간짜리는 셈이 길어 화면 스레드 밖에서 만든다. */
internal class TranscriptPage(val transcript: Transcript, val version: TranscriptVersion) {
    val lines: List<TranscriptLine> get() = transcript.lines
    val rows: List<TranscriptRow> = lines.flatMap(TranscriptLine::toRows)
    val shares: List<SpeakerShare> = transcript.shares()
    private val lineById = lines.associateBy { it.id }

    /** 화자를 나눈 뒤이고, 원문을 보는 중이 아니다. */
    val isEditable: Boolean = version == TranscriptVersion.CORRECTED && lines.any { it.isEditable }
    val hasUncertain: Boolean = rows.any { row -> row.spans.any { row.line.isDim(it.span) } }
    val hasOverlap: Boolean = rows.any { row -> row.spans.any { it.span.isOverlapped } }
    val hasWords: Boolean = rows.any { it.words.isNotEmpty() }
    val hasRecovered: Boolean = rows.any { it.recovered.isNotEmpty() }

    fun line(id: Long?): TranscriptLine? = lineById[id]

    /** 자주 쓰는 단어로 바꿔 적은 곳과 그것이 든 칸. 되돌렸으면 없다. */
    fun wordOf(changeId: Int): Pair<TranscriptRow, RowWord>? =
        rows.firstNotNullOfOrNull { row -> row.words.find { it.change.id == changeId }?.let { row to it } }

    /** 이 단어로 바꿔 적은 곳의 수. 되돌린 것은 세지 않는다. */
    fun countOf(word: String): Int = rows.flatMap { it.words }.map { it.change }.filter { it.word == word }.distinctBy { it.id }.size
}

/** 줄의 화자가 확정일 때만 흐리게 한다. 아니면 이름 자리가 이미 말한다. */
internal fun TranscriptLine.isDim(span: LineSpan) = span.isSpeakerUncertain && speaker is LineSpeaker.Known

private fun TranscriptLine.toRows(): List<TranscriptRow> {
    val rows = mutableListOf<TranscriptRow>()
    var textStart = 0
    val text = StringBuilder()
    var spans = mutableListOf<RowSpan>()
    fun close(isLast: Boolean) {
        val start = spans.firstNotNullOfOrNull { it.span.time?.startMillis } ?: rows.lastOrNull()?.startMillis
        rows += TranscriptRow(
            this, rows.size, isLast, text.toString(), textStart, spans, wordsWithin(textStart, text.length),
            startMillis = if (rows.isEmpty()) startMillis else start ?: startMillis,
        )
        textStart += text.length + 1
        text.clear()
        spans = mutableListOf()
    }
    for (span in spans()) {
        val isFull = spans.size >= MOST_SPANS || spans.size >= ENOUGH_SPANS && text.last() in SENTENCE_ENDS
        if (isFull) close(isLast = false)
        if (text.isNotEmpty()) text.append(' ')
        val start = text.length
        text.append(span.text)
        spans += RowSpan(start, text.length, span)
    }
    close(isLast = true)
    return rows
}

/** 줄의 글에서 [from] 부터 [length] 글자인 칸에 든 것. 칸의 경계에 걸쳤으면 두 칸이 나눠 가진다. */
private fun TranscriptLine.wordsWithin(from: Int, length: Int): List<RowWord> = changes.mapNotNull {
    val start = maxOf(it.start - from, 0)
    val end = minOf(it.end - from, length)
    if (it.isReverted || start >= end) null else RowWord(start, end, it)
}

private const val ENOUGH_SPANS = 40
private const val MOST_SPANS = 80
private const val SENTENCE_ENDS = ".?!…"

/** [positionMillis] 에서 마지막으로 시작한 칸과, 그 안에서 들리는 토막. */
internal fun List<TranscriptRow>.playingAt(positionMillis: Long): PlayingPlace? {
    // 0 을 돌려주지 않으므로 언제나 「끼워 넣을 자리」, 곧 위치 뒤에 시작하는 첫 칸이 나온다.
    val row = -binarySearch { if (it.startMillis <= positionMillis) -1 else 1 } - 2
    if (row < 0) return null
    val span = this[row].spans.indexOfLast { (it.span.time ?: return@indexOfLast false).startMillis <= positionMillis }
    val time = this[row].spans.getOrNull(span)?.span?.time
    // 낱말 사이의 짧은 틈에서 표시가 깜빡이지 않게 조금 더 둔다.
    return PlayingPlace(row, span.takeIf { time != null && positionMillis < time.endMillis + LINGER_MILLIS })
}

private const val LINGER_MILLIS = 400L

/** 줄마다 찾으므로 칸의 경계에 걸친 말도 찾는다. 표시는 앞 칸에만 한다. */
internal fun List<TranscriptRow>.search(query: String): List<SearchMatch> {
    if (query.isBlank()) return emptyList()
    val matches = mutableListOf<SearchMatch>()
    forEachIndexed { first, row ->
        if (row.part != 0) return@forEachIndexed
        var at = first
        for (place in findText(row.line.text, query)) {
            while (place.start >= this[at].textStart + this[at].text.length) at++
            val from = this[at].textStart
            matches += SearchMatch(at, place.start - from, minOf(place.end - from, this[at].text.length))
        }
    }
    return matches
}

/** 다른 화면에서 찾은 줄에서 그 말이 처음 나오는 자리. */
internal fun List<TranscriptRow>.placeOf(found: FoundPlace): SearchMatch? =
    search(found.query).firstOrNull { this[it.row].line.id == found.lineId }

private fun Transcript.shares(): List<SpeakerShare> {
    // 전사하지 못한 구간과 지운 줄은 누구의 말도 아니다.
    val said = lines.filter { !it.isFailed && !it.isRemoved && it.isEditable }.groupBy { it.speaker.person }
    fun share(speaker: Speaker?): SpeakerShare {
        val lines = said[speaker].orEmpty()
        fun millis(lines: List<TranscriptLine>) = lines.sumOf { it.endMillis - it.startMillis }
        return SpeakerShare(speaker, lines.size, millis(lines), millis(lines.filter { it.speaker is LineSpeaker.Likely }))
    }
    return speakers.map(::share) + listOfNotNull(share(null).takeIf { it.lineCount > 0 })
}
