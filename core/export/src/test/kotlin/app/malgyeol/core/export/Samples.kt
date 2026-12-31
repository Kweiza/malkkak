package app.malgyeol.core.export

import java.time.OffsetDateTime

internal val labels = ExportLabels(
    speaker = { "화자 $it" },
    unknownSpeaker = "화자 모름",
    uncertain = "불확실",
    partlyUncertain = "일부 불확실",
    overlapped = "겹쳐 말함",
    failed = "전사하지 못한 부분",
    bookmark = "북마크",
    memo = "메모",
    details = { startedAt, millis -> "${startedAt.toLocalDate()} ${startedAt.toLocalTime()} · ${millis / 60_000}분" },
)

internal fun person(number: Int, name: String? = null, isUncertain: Boolean = false) =
    ExportSpeaker.Person(number, name, isUncertain)

/** 어절마다 [step] 밀리초씩 걸린 발화. */
internal fun spoken(
    startMillis: Long,
    text: String,
    speaker: ExportSpeaker = ExportSpeaker.NotSeparated,
    step: Long = 400,
    change: (Int, ExportSpan) -> ExportSpan = { _, word -> word },
): ExportUtterance {
    val words = text.split(" ").mapIndexed { index, word ->
        change(index, ExportSpan(word, ExportTime(startMillis + index * step, startMillis + (index + 1) * step)))
    }
    return ExportUtterance(startMillis, words.last().time!!.endMillis, speaker, words)
}

/** [from]..[to] 번째 낱말을 [text] 로 바꿔 쓴 발화. 바꾼 말은 그 낱말들이 있던 시간을 통째로 쓴다. */
internal fun ExportUtterance.rewritten(from: Int, to: Int, text: String): ExportUtterance {
    val old = spans.subList(from, to + 1)
    val new = ExportSpan(
        text, ExportTime(old.first().time!!.startMillis, old.last().time!!.endMillis), isEdited = true,
        isSpeakerUncertain = old.any { it.isSpeakerUncertain }, isOverlapped = old.any { it.isOverlapped },
    )
    return copy(spans = spans.take(from) + new + spans.drop(to + 1), isEdited = true)
}

/** 원래 없던 [text] 를 [at] 번째 앞에 끼워 넣은 발화. 언제 한 말인지 모른다. */
internal fun ExportUtterance.inserted(at: Int, text: String) =
    copy(spans = spans.take(at) + ExportSpan(text, time = null, isEdited = true) + spans.drop(at), isEdited = true)

/** 단어마다의 시각을 맞추지 못한 발화. */
internal fun untimed(startMillis: Long, endMillis: Long, speaker: ExportSpeaker, text: String) =
    ExportUtterance(startMillis, endMillis, speaker, listOf(ExportSpan(text, time = null)))

internal fun documentOf(
    vararg utterances: ExportUtterance,
    durationMillis: Long = 4_000_000,
    version: TextVersion = TextVersion.EDITED,
    marks: List<ExportMark> = emptyList(),
) = ExportDocument(
    title = "3분기 *매출* 회의 <초안>",
    startedAt = OffsetDateTime.parse("2026-12-29T15:04:05+09:00"),
    durationMillis = durationMillis,
    version = version,
    utterances = utterances.toList(),
    marks = marks,
)

private val numbers = spoken(12_000, "저희 팀은 삼사분기 매출이 목표를 넘었습니다.", person(3))

/** 기준 출력이 보는 녹음. 형식마다 까다로운 것을 한 번씩 담는다. */
private fun meetingWith(version: TextVersion, numbers: ExportUtterance) = documentOf(
    spoken(1_200, "안녕하세요. 회의 시작하겠습니다.", person(1, "김 팀장")),
    spoken(4_000, "네.", person(2), step = 180),
    // 두 사람이 함께 말하고, 뒤의 두 단어는 누구 말인지 확실하지 않다.
    spoken(5_000, "R&D 예산은 <b>전년</b> 대비 1.5배로 --> 늘었습니다.", person(1, "김 팀장")) { index, word ->
        word.copy(isOverlapped = index == 2, isSpeakerUncertain = index >= 4)
    },
    spoken(5_900, "아, 잠깐만요", person(2, isUncertain = true)),
    // 뒤의 두 단어는 빠졌던 것을 다시 들어 되찾은 말이다. JSON 에만 그렇다고 적힌다.
    spoken(9_000, "- 그건 # 제가 1. 확인 [해] 볼게요_", ExportSpeaker.Unknown) { index, word -> word.copy(isRecovered = index >= 6) },
    numbers,
    // 글은 있지만 단어마다의 시각을 맞추지 못했다.
    untimed(20_000, 24_000, person(2), "시각을 맞추지 못한 말입니다"),
    ExportUtterance(30_000, 55_000, ExportSpeaker.Unknown, spans = emptyList(), isFailed = true),
    // 한 시간을 넘긴 자리에서 쉬지 않고 길게 말한다.
    spoken(
        3_605_040,
        "다음 분기에는 신규 고객을 늘리는 일보다 기존 고객이 떠나지 않게 하는 일에 힘을 쏟으려고 합니다. " +
            "그래서 상담 인력을 두 배로 늘리고 응답 시간을 하루에서 두 시간으로 줄이는 계획을 세웠습니다. 이상입니다.",
        person(1, "김 팀장"),
        step = 350,
    ),
    version = version,
    marks = listOf(
        ExportMark(24_500, "상담 인력 *두 배*?\n- 김 팀장에게 묻기\n\n1. 예산"),
        // 둘째 줄에 남긴 북마크. 그 줄이 시작하는 시각에 있다.
        ExportMark(4_000, memo = null),
        // 한 줄이 이어지는 사이에 적은 메모.
        ExportMark(5_300, "작년 숫자 확인"),
        ExportMark(3_700_000, memo = null),
    ),
)

/** 사람이 한 곳을 바꿔 쓰고 한 곳에 끼워 넣었다. */
internal val meeting = meetingWith(TextVersion.EDITED, numbers.rewritten(2, 2, "3/4분기 총").inserted(5, "크게"))
internal val untouchedMeeting = meetingWith(TextVersion.ORIGINAL, numbers)
