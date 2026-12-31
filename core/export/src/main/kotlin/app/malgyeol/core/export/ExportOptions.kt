package app.malgyeol.core.export

import java.time.OffsetDateTime

data class ExportOptions(
    val includeSpeakers: Boolean = true,
    /** 끄면 이름을 붙인 화자도 번호로만 적는다. */
    val includeSpeakerNames: Boolean = true,
    /** 말한 시각. 자막은 시각이 있어야 자막이라 이 값을 보지 않는다. */
    val includeTimestamps: Boolean = true,
    /** 북마크와 메모. 혼자 보려고 적은 것일 수 있어 고를 때만 넣는다. 자막에는 넣지 않는다. */
    val includeMarks: Boolean = false,
)

/** 파일에 들어가는 사람 말. 언어는 부르는 쪽이 정한다. */
class ExportLabels(
    val speaker: (number: Int) -> String,
    val unknownSpeaker: String,
    /** 이 화자라고 확신할 수 없다. */
    val uncertain: String,
    /** 화자는 맞지만 몇 단어는 다른 사람의 말일 수 있다. */
    val partlyUncertain: String,
    val overlapped: String,
    /** 전사하지 못한 구간의 글 자리에 적는다. */
    val failed: String,
    val bookmark: String,
    val memo: String,
    /** 제목 아래 한 줄. 「2026년 12월 29일 오후 3:04 · 1시간 2분」. */
    val details: (startedAt: OffsetDateTime, durationMillis: Long) -> String,
)

enum class ExportFormat(val extension: String, val mimeType: String, val isSubtitle: Boolean) {
    TXT("txt", "text/plain", isSubtitle = false),
    SRT("srt", "application/x-subrip", isSubtitle = true),
    VTT("vtt", "text/vtt", isSubtitle = true),
    MARKDOWN("md", "text/markdown", isSubtitle = false),
    JSON("json", "application/json", isSubtitle = false),
}

/** 전사 결과를 파일 하나의 글로 만든다. 같은 입력이면 늘 같은 글이 나온다. 파일로 쓸 때는 UTF-8 이다. */
fun ExportDocument.render(format: ExportFormat, options: ExportOptions, labels: ExportLabels): String {
    val sorted = copy(
        utterances = utterances.sortedBy { it.startMillis },
        marks = if (options.includeMarks) marks.sortedBy { it.startMillis } else emptyList(),
    )
    val lines = LineReader(options, labels)
    return when (format) {
        ExportFormat.TXT -> renderText(sorted, options, lines)
        ExportFormat.MARKDOWN -> renderMarkdown(sorted, options, lines)
        ExportFormat.SRT -> renderSrt(buildCues(sorted, lines))
        ExportFormat.VTT -> renderVtt(buildCues(sorted, lines))
        ExportFormat.JSON -> renderJson(sorted, options)
    }
}
