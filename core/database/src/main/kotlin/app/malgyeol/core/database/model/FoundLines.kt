package app.malgyeol.core.database.model

/**
 * 녹음 하나에서 찾은 줄.
 *
 * @property total 찾은 줄의 수. [lines] 에는 앞의 몇 줄만 있을 수 있다.
 */
data class FoundLines(val total: Int, val lines: List<FoundLine>)

/** @property id 결과 화면의 [TranscriptLine.id]. 거기로 바로 간다. */
data class FoundLine(
    val id: Long,
    val startMillis: Long,
    val speaker: LineSpeaker,
    /** 지금 보이는 글. 고친 줄이면 고친 글이다. */
    val text: String,
)
