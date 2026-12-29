package app.malgyeol.core.export

import java.time.OffsetDateTime

internal val labels = ExportLabels(
    speaker = { "화자 $it" },
    unknownSpeaker = "화자 모름",
    uncertain = "불확실",
    partlyUncertain = "일부 불확실",
    overlapped = "겹쳐 말함",
    failed = "전사하지 못한 부분",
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
    edited: String? = null,
    change: (Int, ExportWord) -> ExportWord = { _, word -> word },
): ExportUtterance {
    val words = text.split(" ").mapIndexed { index, word ->
        change(index, ExportWord(word, startMillis + index * step, startMillis + (index + 1) * step))
    }
    return ExportUtterance(startMillis, words.last().endMillis, speaker, text, edited, words)
}

internal fun documentOf(vararg utterances: ExportUtterance, durationMillis: Long = 4_000_000) = ExportDocument(
    title = "3분기 *매출* 회의 <초안>",
    startedAt = OffsetDateTime.parse("2026-12-29T15:04:05+09:00"),
    durationMillis = durationMillis,
    utterances = utterances.toList(),
)

/** 기준 출력이 보는 녹음. 형식마다 까다로운 것을 한 번씩 담는다. */
internal val meeting = documentOf(
    spoken(1_200, "안녕하세요. 회의 시작하겠습니다.", person(1, "김 팀장")),
    spoken(4_000, "네.", person(2), step = 180),
    // 두 사람이 함께 말하고, 뒤의 두 단어는 누구 말인지 확실하지 않다.
    spoken(5_000, "R&D 예산은 <b>전년</b> 대비 1.5배로 --> 늘었습니다.", person(1, "김 팀장")) { index, word ->
        word.copy(isOverlapped = index == 2, isSpeakerUncertain = index >= 4)
    },
    spoken(5_900, "아, 잠깐만요", person(2, isUncertain = true)),
    spoken(9_000, "- 그건 # 제가 1. 확인 [해] 볼게요_", ExportSpeaker.Unknown),
    // 사람이 가운데를 고쳤다.
    spoken(12_000, "저희 팀은 삼사분기 매출이 목표를 넘었습니다.", person(3), edited = "저희 팀은 3/4분기 총 매출이 목표를 넘었습니다."),
    // 글은 있지만 단어마다의 시각을 맞추지 못했다.
    ExportUtterance(20_000, 24_000, person(2), "시각을 맞추지 못한 말입니다"),
    ExportUtterance(30_000, 55_000, ExportSpeaker.Unknown, originalText = "", isFailed = true),
    // 한 시간을 넘긴 자리에서 쉬지 않고 길게 말한다.
    spoken(
        3_605_040,
        "다음 분기에는 신규 고객을 늘리는 일보다 기존 고객이 떠나지 않게 하는 일에 힘을 쏟으려고 합니다. " +
            "그래서 상담 인력을 두 배로 늘리고 응답 시간을 하루에서 두 시간으로 줄이는 계획을 세웠습니다. 이상입니다.",
        person(1, "김 팀장"),
        step = 350,
    ),
)
